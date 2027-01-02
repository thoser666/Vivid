package com.vivid.feature.streaming

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/** Ein Replay-Eintrag der Bibliothek. */
data class ReplayItem(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
    /** Pfad des Thumbnail-JPEGs (null = noch nicht geladen oder nicht erzeugbar). */
    val thumbnailPath: String? = null,
    /** Number of persisted highlight marks for the recording (#584). */
    val highlightCount: Int = 0,
)

/** Result of exporting highlight clips for one recording (#584). */
data class HighlightExportResult(val exportedCount: Int, val failed: Boolean)

/** UI-Zustand der Replay-Bibliothek. */
data class ReplayLibraryUiState(
    val items: List<ReplayItem> = emptyList(),
    val loading: Boolean = false,
    /** Replay, das zur Bestätigung des Löschens ausgewählt wurde. */
    val deleteCandidate: ReplayItem? = null,
    /** Replay, das gerade im Player geöffnet ist. */
    val playing: ReplayItem? = null,
    /** Replay, das als Stream-Videoquelle aktiviert wurde (für die UI-Bestätigung). */
    val usedAsSource: ReplayItem? = null,
    /** True while highlight clips are being exported. */
    val exporting: Boolean = false,
    /** Last highlight export result, cleared by the UI after showing it. */
    val exportResult: HighlightExportResult? = null,
)

/**
 * ViewModel der Replay-Bibliothek: lädt die MP4-Liste, löscht Einträge
 * (einzeln/alles), erzeugt den Share-Intent und aktiviert ein Replay als
 * Stream-Videoquelle („Replay als Szenen-Quelle“, PARITY Row Replays).
 * Die Wiedergabe selbst rendert [com.vivid.feature.playback.StreamPlayer] mit der
 * FileProvider-Uri. Thumbnails werden pro Eintrag asynchron geladen/erzeugt (Dispatchers.IO).
 */
@HiltViewModel
class ReplayLibraryViewModel @Inject constructor(
    private val library: ReplayLibrary,
    private val thumbnails: ReplayThumbnailStore,
    @ApplicationContext private val appContext: Context,
    private val streamingEngine: StreamingEngine,
    private val clipService: HighlightClipService,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReplayLibraryUiState())
    val uiState: StateFlow<ReplayLibraryUiState> = _uiState.asStateFlow()

    /** Lädt die Replays neu (Liste sofort, Thumbnails asynchron pro Eintrag). */
    fun refresh() {
        _uiState.value = _uiState.value.copy(loading = true)
        viewModelScope.launch {
            val items = library.items().map(::toItem)
            _uiState.value = _uiState.value.copy(items = items, loading = false)
            // Thumbnails asynchron nachschieben: pro Eintrag ein IO-Job, das UI
            // aktualisiert sich jeweils, wenn das JPEG bereitsteht.
            items.forEach { item ->
                launch(Dispatchers.IO) {
                    val thumb = runCatching { thumbnails.loadOrCreate(item.file) }.getOrNull()
                    val path = thumb?.absolutePath
                    _uiState.update { state ->
                        state.copy(
                            items = state.items.map {
                                if (it.file == item.file) it.copy(thumbnailPath = path) else it
                            },
                        )
                    }
                }
            }
        }
    }

    /** Öffnet ein Replay im Player (FileProvider-Uri für den Media3-Player). */
    fun open(item: ReplayItem) {
        _uiState.value = _uiState.value.copy(playing = item)
    }

    /**
     * Aktiviert das Replay als Stream-Videoquelle (Loop-Wiedergabe, Basis für
     * „Replay als Szenen-Quelle“).
     *
     * @return true, wenn die Quelle gewechselt hat.
     */
    fun useAsSource(item: ReplayItem): Boolean {
        val ok = streamingEngine.useReplayAsSource(item.file)
        if (ok) {
            _uiState.value = _uiState.value.copy(usedAsSource = item)
        }
        return ok
    }

    /** Verwirft die „Als Quelle verwendet“-Bestätigung (nur UI-Zustand). */
    fun dismissUsedAsSource() {
        _uiState.value = _uiState.value.copy(usedAsSource = null)
    }

    /** Exports the marked highlight clips of [item] into the gallery (#584). */
    fun exportHighlights(item: ReplayItem) {
        if (_uiState.value.exporting) return
        _uiState.value = _uiState.value.copy(exporting = true, exportResult = null)
        viewModelScope.launch {
            val result = runCatching { clipService.export(item.file) }
                .getOrElse { HighlightClipService.Result(failed = 1) }
            _uiState.value = _uiState.value.copy(
                exporting = false,
                exportResult = HighlightExportResult(result.exported.size, failed = result.failed > 0),
            )
        }
    }

    /** Clears the last export result after the UI showed it. */
    fun dismissExportResult() {
        _uiState.value = _uiState.value.copy(exportResult = null)
    }

    /** Schließt den Player. */
    fun close() {
        _uiState.value = _uiState.value.copy(playing = null)
    }

    /** Fordert Lösch-Bestätigung an. */
    fun requestDelete(item: ReplayItem) {
        _uiState.value = _uiState.value.copy(deleteCandidate = item)
    }

    /** Verwirft die Lösch-Anfrage. */
    fun dismissDelete() {
        _uiState.value = _uiState.value.copy(deleteCandidate = null)
    }

    /** Löscht das Bestätigungs-Replay und lädt die Liste neu. */
    fun confirmDelete() {
        val candidate = _uiState.value.deleteCandidate ?: return
        _uiState.value = _uiState.value.copy(deleteCandidate = null)
        viewModelScope.launch {
            library.delete(candidate.file)
            refresh()
        }
    }

    /** Löscht alle Replays und lädt die Liste neu. */
    fun confirmDeleteAll() {
        viewModelScope.launch {
            library.deleteAll()
            refresh()
        }
    }

    /**
     * Erzeugt den Teilen-Intent (video/mp4) über den FileProvider.
     *
     * @return null, wenn die Datei nicht mehr existiert.
     */
    fun shareIntent(item: ReplayItem): Intent? {
        val file = item.file
        if (!file.exists()) return null
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            file,
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun toItem(file: File) = ReplayItem(
        file = file,
        name = file.name,
        sizeBytes = file.length(),
        lastModified = file.lastModified(),
        highlightCount = library.highlightCount(file),
    )
}
