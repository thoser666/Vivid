package com.vivid.feature.settings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vivid.core.data.SettingsRepository
import com.vivid.core.log.LogBuffer
import com.vivid.core.log.LogEntry
import com.vivid.core.log.LogLevel
import com.vivid.core.log.LogStore
import com.vivid.core.log.isAtLeast
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * UI-Zustand des Log-Screens (Kategorie „Logs & Diagnose“).
 */
data class LogsUiState(
    /** Alle Einträge innerhalb der Vorhaltezeit, neueste zuerst (ggf. gefiltert). */
    val entries: List<LogEntry> = emptyList(),
    /** Vorhaltezeit in Tagen (1–30). */
    val retentionDays: Int = LogsDefaults.DEFAULT_RETENTION_DAYS,
    /** Anzahl der markierten Abstürze in der aktuellen Vorhaltezeit. */
    val crashCount: Int = 0,
    /** true = nur Fehler/Crashes anzeigen. */
    val errorsOnly: Boolean = false,
    /** Freitext-Suchfilter über die Log-Nachrichten (case-insensitive Teilstring); leer = kein Filter. */
    val searchQuery: String = "",
)

/**
 * ViewModel des Log-Screens: kombiniert den Live-Puffer ([LogBuffer]) mit der
 * persistierten Tages-Historie ([LogStore]) innerhalb der konfigurierbaren
 * Vorhaltezeit, zählt markierte Abstürze ([LogEntry.isCrash]) und erlaubt das
 * Ändern der Vorhaltezeit (Rotation), das Filtern auf Fehler/Crashes, das
 * Durchsuchen der Nachrichten per Freitext-Filter sowie das Leeren (Puffer + Dateien).
 */
@HiltViewModel
class SettingsLogsViewModel @Inject constructor(
    private val logBuffer: LogBuffer,
    private val logStore: LogStore,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    /** Stand vor dem letzten [clearLogs] — Grundlage für [undoClearLogs]. */
    private var clearedSnapshot: List<LogEntry> = emptyList()

    private val retention = MutableStateFlow(LogsDefaults.DEFAULT_RETENTION_DAYS)
    private val history = MutableStateFlow<List<LogEntry>>(emptyList())
    private val errorsOnly = MutableStateFlow(false)
    private val searchQuery = MutableStateFlow("")

    val uiState: StateFlow<LogsUiState> = combine(
        logBuffer.entries,
        retention,
        history,
        errorsOnly,
        searchQuery,
    ) { live, ret, hist, onlyErrors, query ->
        val merged = mergeEntries(hist, live)
        var filtered = if (onlyErrors) {
            // Null-tolerant: ein Eintrag ohne Level (Gson-Altzeile) ist kein
            // Fehler und darf den Filter nie per Enum.compareTo crashen.
            merged.filter { it.isCrash || it.level.isAtLeast(LogLevel.ERROR) }
        } else {
            merged
        }
        if (query.isNotBlank()) {
            val needle = query.trim()
            filtered = filtered.filter { it.message.contains(needle, ignoreCase = true) }
        }
        LogsUiState(
            entries = filtered.sortedByDescending { it.timestampMillis },
            retentionDays = ret,
            crashCount = merged.count { it.isCrash },
            errorsOnly = onlyErrors,
            searchQuery = query,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LogsUiState())

    init {
        viewModelScope.launch {
            val saved = settingsRepository.appSettingsFlow.first().logsRetentionDays
            val clamped = saved.coerceIn(LogsDefaults.MIN_RETENTION_DAYS, LogsDefaults.MAX_RETENTION_DAYS)
            retention.value = clamped
            logStore.prune(clamped)
            history.value = logStore.load(clamped)
        }
    }

    /** Vorhaltezeit ändern (1–30): persistieren, alte Tage löschen, Historie neu laden. */
    fun setRetentionDays(days: Int) {
        val clamped = days.coerceIn(LogsDefaults.MIN_RETENTION_DAYS, LogsDefaults.MAX_RETENTION_DAYS)
        viewModelScope.launch {
            settingsRepository.updateLogsRetentionDays(clamped)
            retention.value = clamped
            logStore.prune(clamped)
            history.value = logStore.load(clamped)
        }
    }

    /** Filter „nur Fehler & Crashes“ umschalten. */
    fun toggleErrorsOnly() {
        errorsOnly.value = !errorsOnly.value
    }

    /** Freitext-Suchfilter setzen (case-insensitiver Teilstring über [LogEntry.message]; leer = aus). */
    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    /** Setzt Such- und Fehlerfilter zurück (Aktion des leeren Zustands). */
    fun resetFilters() {
        errorsOnly.value = false
        searchQuery.value = ""
    }

    /** Liest die Tagesdateien neu ein (Aktion des leeren Zustands ohne Filter). */
    fun reload() {
        viewModelScope.launch { history.value = logStore.load(retention.value) }
    }

    /**
     * Leert Puffer + persistierte Logs (alle Tage) und merkt sich den Stand
     * für [undoClearLogs]. Der Schnappschuss ist die **vollständige** Menge aus
     * Historie und Live-Puffer (nicht die gefilterte Anzeige), damit Undo auch
     * gerade ausgeblendete Einträge zurückbringt.
     */
    fun clearLogs() {
        clearedSnapshot = mergeEntries(history.value, logBuffer.snapshot())
        logBuffer.clear()
        viewModelScope.launch {
            logStore.clear()
            history.value = emptyList()
        }
    }

    /**
     * Holt die zuletzt geleerten Logs zurück (Undo der Snackbar).
     *
     * Die Einträge gehen erneut durch Puffer und Tagesdatei; die Deduplizierung
     * in [mergeEntries] verhindert doppelte Zeilen, falls Timber parallel
     * dieselbe Meldung schreibt. Ohne vorheriges [clearLogs] ist der Aufruf ein
     * No-op.
     */
    fun undoClearLogs() {
        val restored = clearedSnapshot
        if (restored.isEmpty()) return
        clearedSnapshot = emptyList()
        restored.forEach { entry ->
            logBuffer.add(entry)
            logStore.add(entry)
        }
        viewModelScope.launch { history.value = logStore.load(retention.value) }
    }

    /**
     * Dedupliziert die persistierte Historie gegen den Live-Puffer (der Tree
     * schreibt in beide) über Zeitstempel+Message und gibt chronologisch
     * aufsteigend zurück.
     */
    private fun mergeEntries(history: List<LogEntry>, live: List<LogEntry>): List<LogEntry> {
        val seen = HashSet<Pair<Long, String>>(history.size + live.size)
        return (history + live).filter { seen.add(it.timestampMillis to it.message) }
    }
}

/** Konstanten für die Log-Vorhaltezeit (1–30 Tage, Default 7). */
object LogsDefaults {
    const val DEFAULT_RETENTION_DAYS = 7
    const val MIN_RETENTION_DAYS = 1
    const val MAX_RETENTION_DAYS = 30
}