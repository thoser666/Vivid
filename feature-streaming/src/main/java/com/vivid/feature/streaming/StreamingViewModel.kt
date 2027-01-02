package com.vivid.feature.streaming

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vivid.core.data.AudioChainIssue
import com.vivid.core.data.AudioChainRepository
import com.vivid.core.data.AudioChainState
import com.vivid.core.data.EncoderCapabilities
import com.vivid.core.data.MicBypassReason
import com.vivid.core.data.PrivacyZone
import com.vivid.core.data.SceneComposition
import com.vivid.core.data.SceneRepository
import com.vivid.core.data.SceneSourceType
import com.vivid.core.data.SceneVideoSource
import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.StreamScene
import com.vivid.core.data.ZoneRepository
import com.vivid.core.data.effectiveComposition
import com.vivid.feature.streaming.scene.AutoSceneSwitcher
import com.vivid.feature.streaming.scene.SceneController
import com.vivid.feature.streaming.scene.editor.SceneEditorSession
import com.vivid.feature.streaming.scene.editor.SceneEditorState
import com.vivid.feature.streaming.source.VideoSourceKind
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class StreamingViewModel @Inject constructor(
    val streamingEngine: StreamingEngine,
    private val settingsRepository: SettingsRepository,
    private val streamingServiceLauncher: StreamingServiceLauncher,
    private val sceneRepository: SceneRepository,
    private val sceneController: SceneController,
    private val autoSceneSwitcher: AutoSceneSwitcher,
    private val zoneRepository: ZoneRepository,
    private val streamStartCoordinator: StreamStartCoordinator,
    private val audioChainRepository: AudioChainRepository,
) : ViewModel() {

    /**
     * P1: Merker für einen Master-Toggle, den die Engine abgelehnt hat (keine
     * Kamera/GL — z. B. App-Start mit aktivierter Anonymisierung vor der
     * Kamera-Initialisierung). Wird beim Go-Live nachgeholt (Skizze §5 P1).
     */
    private val pendingPrivacyToggle = MutableStateFlow<Boolean?>(null)

    private val _sceneEditor = MutableStateFlow<SceneEditorState?>(null)
    val sceneEditor: StateFlow<SceneEditorState?> = _sceneEditor
    private var editorSession: SceneEditorSession? = null
    private var editorOriginalComposition: SceneComposition? = null
    private var editorOriginalCamera: String? = null
    private var editorOriginalAutoSwitch = false
    private var editorOriginalEmpty = false

    fun openSceneEditor(scene: StreamScene) {
        if (editorSession != null || streamingEngine.streamingState.value is StreamingState.Preparing) return
        editorOriginalComposition = streamingEngine.sceneComposition.value
        editorOriginalEmpty = streamingEngine.isSceneEmpty()
        editorOriginalCamera = streamingEngine.currentSceneCameraId
        editorOriginalAutoSwitch = autoSceneSwitcher.enabled.value
        autoSceneSwitcher.setEnabled(false)
        val liveGraph = streamingEngine.sceneComposition.value
        var graph = liveGraph ?: scene.effectiveComposition()
        if (scene.composition == null && liveGraph == null) {
            val size = streamingEngine.scenePreviewSize()
            graph = graph.copy(
                canvasWidth = size.first, canvasHeight = size.second,
                sources = graph.sources.map {
                    if (it.type == SceneSourceType.CAMERA) it.copy(locator = editorOriginalCamera.orEmpty()) else it
                },
            )
        }
        editorSession = SceneEditorSession(scene, graph)
        publishEditor()
    }

    /** All draft mutations pass through one preview path; dragging never writes DataStore. */
    fun editScene(action: SceneEditorSession.() -> Unit) {
        val session = editorSession ?: return
        if (session.state.saving) return
        session.action()
        publishEditor()
    }

    private fun publishEditor() {
        val state = editorSession?.state ?: return
        _sceneEditor.value = state
        streamingEngine.setSceneComposition(state.composition, animate = false)
        streamingEngine.setSceneEmpty(false)
    }

    fun saveSceneEditor() {
        val session = editorSession ?: return
        if (session.state.saving) return
        session.endGesture()
        session.setSaving(true)
        _sceneEditor.value = session.state
        viewModelScope.launch {
            runCatching {
                sceneRepository.saveScene(session.state.scene)
                sceneRepository.setActiveScene(session.state.scene.id)
                finishEditor(restore = false)
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException || error !is Exception) throw error
                session.setSaving(false, failed = true)
                _sceneEditor.value = session.state
            }
        }
    }

    fun grantSceneProjection(sourceId: String, resultCode: Int, data: android.content.Intent): Boolean =
        streamingServiceLauncher.startSceneProjection(sourceId, resultCode, data)

    fun cancelSceneEditor() {
        if (editorSession?.state?.saving == true) return
        finishEditor(restore = true)
    }

    private fun finishEditor(restore: Boolean) {
        if (editorSession == null) return
        if (restore) {
            editorOriginalCamera?.let { streamingEngine.selectLens(it) }
            streamingEngine.setSceneComposition(editorOriginalComposition, animate = false)
            streamingEngine.setSceneEmpty(editorOriginalEmpty)
        }
        editorSession = null
        _sceneEditor.value = null
        autoSceneSwitcher.setEnabled(editorOriginalAutoSwitch)
    }

    override fun onCleared() {
        finishEditor(restore = true)
    }

    // --- Szenen (Basic Scenes) + Auto-Scene-Switcher ---

    /** Alle gespeicherten Szenen (Anlage-Reihenfolge). */
    val scenes: Flow<List<StreamScene>> = sceneRepository.scenesFlow
    val appSettings get() = settingsRepository.appSettingsFlow

    val savedWidgetLayout get() = sceneRepository.savedLayoutFlow
    fun saveWidgetLayout(layout: com.vivid.core.data.SceneWidget) { viewModelScope.launch { sceneRepository.saveLayout(layout) } }
    val widgets get() = sceneRepository.widgetsFlow
    val libraryInitialized get() = sceneRepository.libraryInitializedFlow

    fun initializeWidgets(defaultName: String, names: Map<com.vivid.core.data.WidgetType, String>) {
        viewModelScope.launch { sceneRepository.initializeLibrary(settingsRepository.appSettingsFlow.first(), defaultName, names) }
    }

    fun updateScene(scene: StreamScene) { viewModelScope.launch { sceneRepository.saveScene(scene) } }
    fun reorderScenes(ids: List<String>) { viewModelScope.launch { sceneRepository.reorderScenes(ids) } }
    fun updateWidget(widget: com.vivid.core.data.StreamWidget) { viewModelScope.launch { sceneRepository.saveWidget(widget) } }
    fun updateWidgetScenes(widget: com.vivid.core.data.StreamWidget, visibility: Map<String, Boolean>) {
        viewModelScope.launch { sceneRepository.saveWidgetWithSceneVisibility(widget, visibility) }
    }
    fun deleteWidget(id: String) { viewModelScope.launch { sceneRepository.deleteWidget(id) } }
    fun reorderWidgets(ids: List<String>) { viewModelScope.launch { sceneRepository.reorderWidgets(ids) } }

    /** ID der zuletzt angewendeten Szene (null = keine aktiv). */
    val activeSceneId: Flow<String?> = sceneRepository.activeSceneIdFlow

    /** Auto-Scene-Switcher: an/aus + Intervall (Sekunden). */
    val autoSwitchEnabled: StateFlow<Boolean> = autoSceneSwitcher.enabled
    val autoSwitchIntervalSeconds: StateFlow<Long> = autoSceneSwitcher.intervalSeconds

    /**
     * Befunde des Stream-Selbst-Checks (werden vor dem Go-Live im UI angezeigt).
     * Die Meldungen sind String-Ressourcen (i18n) — die UI löst sie per
     * `stringResource` auf, daher gibt es keinen vorkomponierten String mehr.
     */
    val configIssues: StateFlow<List<StreamConfigIssue>> = streamStartCoordinator.configIssues

    val audioChainState: StateFlow<AudioChainState> = audioChainRepository.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioChainState())

    /** Reference of the last scene bus preset that could not be resolved. */
    val audioBusPresetNotice: StateFlow<String?> get() = audioChainRepository.busPresetNotice

    fun dismissAudioBusPresetNotice() {
        audioChainRepository.dismissBusPresetNotice()
    }

    fun setMicMuted(muted: Boolean) {
        viewModelScope.launch { audioChainRepository.setMuted(muted) }
    }

    fun selectAudioPreset(presetId: String) {
        viewModelScope.launch { audioChainRepository.selectPreset(presetId) }
    }

    init {
        runConfigCheck()
        viewModelScope.launch {
            audioChainRepository.state.distinctUntilChanged().collect { state ->
                streamingEngine.configureAudioChain(
                    state.document,
                    if (state.issue == AudioChainIssue.FUTURE_SCHEMA) MicBypassReason.UNSUPPORTED_SCHEMA else null,
                )
            }
        }
        viewModelScope.launch {
            settingsRepository.appSettingsFlow.map { it.cameraControls }.distinctUntilChanged().collect {
                streamingEngine.configureCameraControls(it)
            }
        }
        viewModelScope.launch {
            settingsRepository.appSettingsFlow.map { PreviewVideoConfiguration(it) }.distinctUntilChanged().collect {
                streamingEngine.configurePreviewVideo(it)
            }
        }
        // P1: Anonymisierung — persistierten Soll-Zustand (Zonen + Master-Toggle)
        // in die Engine übernehmen. Ohne Kamera/GL bleiben die Engine-Aufrufe
        // No-Ops; beim Stream-Start wendet die Engine den Soll-Zustand selbst an.
        viewModelScope.launch {
            streamingEngine.setPrivacyZones(zoneRepository.zonesFlow.first())
            if (zoneRepository.privacyEnabledFlow.first()) {
                if (!streamingEngine.setPrivacyEnabled(true)) {
                    pendingPrivacyToggle.value = true
                }
            }
            // P2: „Gesichter unkenntlich machen“ — der Toggle überlebt den
            // App-Neustart; die Engine merkt sich den Wunsch und schaltet die
            // Erkennung beim nächsten Kamera-Attach ein (Skizze §5).
            if (zoneRepository.faceBlurEnabledFlow.first()) {
                streamingEngine.setFaceBlurEnabled(true)
            }
            // P2b: „Ganzbild verpixeln“ — reiner Render-Zustand des Privacy-
            // Filters; wird sofort übernommen, wirksam sobald die Privacy-
            // Kette hängt (Master-Toggle).
            if (zoneRepository.fullFrameBlurEnabledFlow.first()) {
                streamingEngine.setFullFramePrivacy(true)
            }
            // P4.1: „Umgebung verpixeln“ — der Render erzeugt die
            // Porträt-Maske beim Einschalten selbst; ohne Master-Toggle ist
            // der Privacy-Render nicht in der Kette und der Zustand wartet.
            if (zoneRepository.environmentBlurEnabledFlow.first()) {
                streamingEngine.setEnvironmentBlur(true)
            }
        }
    }

    /** Fähigkeiten-Erkennung (im Test austauschbar). */
    internal var encoderCapabilities: EncoderCapabilities
        get() = streamStartCoordinator.encoderCapabilities
        set(value) { streamStartCoordinator.encoderCapabilities = value }

    /** Führt den Selbst-Check mit den aktuell gespeicherten Einstellungen aus. */
    fun runConfigCheck() {
        viewModelScope.launch { streamStartCoordinator.checkSettings() }
    }

    /** Apply the same saved-settings preparation as a remote start. */
    fun startStream() {
        viewModelScope.launch {
            streamStartCoordinator.start {
                pendingPrivacyToggle.value?.let { desired ->
                    if (streamingEngine.setPrivacyEnabled(desired)) {
                        pendingPrivacyToggle.value = null
                    }
                }
            }
        }
    }

    fun stopStream() {
        streamingServiceLauncher.stopStreaming()
    }

    // --- Replay-Aufnahme (Record-to-Disk) ---

    /**
     * Startet/stoppt die lokale MP4-Aufnahme. Beim Start wird die gespeicherte
     * Audio-Konfiguration (ReplayAudioMode) berücksichtigt: VIDEO_ONLY erzeugt
     * eine Aufnahme ohne Audiospur.
     */
    fun toggleReplay(onStartResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            if (streamingEngine.replayState.value is ReplayState.Recording) {
                streamingEngine.stopReplay()
            } else {
                val settings = settingsRepository.appSettingsFlow.first()
                onStartResult(streamingEngine.startConfiguredReplay(settings))
            }
        }
    }

    // --- Szenen-Aktionen ---

    /**
     * Speichert die aktuelle Konfiguration (Videoquelle, Widget, Stream-Ziel)
     * als neue Szene. Ein leerer Name ist ein No-op (die UI erzwingt einen
     * Namen über den lokalisierten Standardwert).
     */
    fun saveScene(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val settings = settingsRepository.appSettingsFlow.first()
            val scene = StreamScene(
                id = UUID.randomUUID().toString(),
                name = trimmed,
                widgets = emptyList(),
                videoSource = streamingEngine.activeSourceKind.value.toSceneVideoSource(),
                replayPath = streamingEngine.activeReplayFile?.absolutePath,
                widgetEnabled = settings.widgetEnabled,
                widgetShowTime = settings.widgetShowTime,
                widgetShowLocation = settings.widgetShowLocation,
                widgetShowSpeed = settings.widgetShowSpeed,
                widgetShowAltitude = settings.widgetShowAltitude,
                widgetTemplate = settings.widgetTemplate,
                streamUrl = settings.streamUrl,
                streamKey = settings.streamKey,
                streamUseTls = settings.streamUseTls,
                composition = streamingEngine.sceneComposition.value,
            )
            sceneRepository.saveScene(scene)
        }
    }

    /** Wendet eine Szene an (Stream-Ziel, Widget, Videoquelle). */
    fun applyScene(scene: StreamScene) {
        viewModelScope.launch { sceneController.applyScene(scene) }
    }

    /** Löscht eine Szene (inkl. aktiver Markierung, falls sie aktiv war). */
    fun deleteScene(sceneId: String) {
        viewModelScope.launch { sceneRepository.deleteScene(sceneId) }
    }

    /**
     * Stellt eine gelöschte Szene wieder her (Undo der Lösch-Snackbar).
     *
     * `saveScene` legt die Szene mit ihrer alten id wieder an, damit
     * Platzierungen, Auto-Switch-Bezüge und das aktive Markup erhalten bleiben;
     * [wasActive] setzt die vorher aktive Szene erneut.
     */
    fun restoreScene(scene: StreamScene, wasActive: Boolean) {
        viewModelScope.launch {
            sceneRepository.saveScene(scene)
            if (wasActive) sceneRepository.setActiveScene(scene.id)
        }
    }

    /**
     * Stellt ein gelöschtes Widget samt seiner Szenen-Platzierungen wieder her
     * (Undo der Lösch-Snackbar).
     *
     * `deleteWidget` entfernt das Widget und alle Platzierungen; deshalb werden
     * die Szenen aus dem Schnappschuss erneut geschrieben — sonst käme das
     * Widget ohne Position und Sichtbarkeit zurück.
     */
    fun restoreWidget(widget: com.vivid.core.data.StreamWidget, scenesAtDeletion: List<StreamScene>) {
        viewModelScope.launch {
            sceneRepository.saveWidget(widget)
            scenesAtDeletion.forEach { sceneRepository.saveScene(it) }
        }
    }

    /** Auto-Wechsel an/aus. */
    fun setAutoSwitchEnabled(enabled: Boolean) {
        autoSceneSwitcher.setEnabled(enabled)
    }

    /** Auto-Wechsel-Intervall (Sekunden, geclampt auf das Minimum). */
    fun setAutoSwitchIntervalSeconds(seconds: Long) {
        autoSceneSwitcher.setIntervalSeconds(seconds)
    }

    // --- Datenschutz-Anonymisierung (P1/P2, Skizze §5) ---

    /** Persistierte manuelle Zonen (Anlage-Reihenfolge, max. 4). */
    val privacyZones: Flow<List<PrivacyZone>> = zoneRepository.zonesFlow

    /** Persistierter Master-Toggle „Anonymisierung“ (Default aus). */
    val privacyEnabled: Flow<Boolean> = zoneRepository.privacyEnabledFlow

    /**
     * Persistierter P2-Toggle „Gesichter unkenntlich machen“ (Default aus).
     * Wirkt nur zusammen mit [privacyEnabled] — die Engine zieht beide.
     */
    val faceBlurEnabled: Flow<Boolean> = zoneRepository.faceBlurEnabledFlow

    /**
     * Persistierter P2b-Toggle „Ganzbild verpixeln“ (Default aus). Wirkt nur
     * zusammen mit [privacyEnabled], aber unabhängig von Zonen/Gesichtern:
     * das ganze Bild wird grob verpixelt (Skizze §5, P2b).
     */
    val fullFrameBlurEnabled: Flow<Boolean> = zoneRepository.fullFrameBlurEnabledFlow

    /**
     * Persistierter P4.1-Toggle „Umgebung verpixeln“ (Default aus). Wirkt nur
     * zusammen mit [privacyEnabled]: alles außerhalb der Personen-Maske wird
     * grob verpixelt, die Person bleibt scharf (Skizze §11.4).
     */
    val environmentBlurEnabled: Flow<Boolean> = zoneRepository.environmentBlurEnabledFlow

    /**
     * Capability der Hardware-Gesichtserkennung: `null` = noch nie versucht,
     * `false` = Gerät ohne Face-Modus. Das UI zeigt diesen Fall später als
     * Hinweis an; die manuellen Zonen bleiben davon unberührt (Skizze §8).
     */
    val faceDetectionAvailable: StateFlow<Boolean?> = streamingEngine.faceDetectionAvailable

    /**
     * Setzt den Master-Toggle „Anonymisierung“: persistiert und sofort an die
     * Engine. Lehnt die Engine ab (keine Kamera/GL — Stream aus), wird der
     * Wunsch gemerkt und beim Stream-Start aus der Persistenz nachgeholt.
     */
    fun setPrivacyEnabled(enabled: Boolean) {
        viewModelScope.launch {
            zoneRepository.setPrivacyEnabled(enabled)
            if (!streamingEngine.setPrivacyEnabled(enabled)) {
                pendingPrivacyToggle.value = enabled
            }
        }
    }

    /**
     * Setzt den P2-Toggle „Gesichter unkenntlich machen“: persistiert und
     * sofort an die Engine. Die Engine lehnt diesen Toggle nie ab (sie merkt
     * sich den Wunsch und wendet ihn beim nächsten Kamera-Attach an).
     */
    fun setFaceBlurEnabled(enabled: Boolean) {
        viewModelScope.launch {
            zoneRepository.setFaceBlurEnabled(enabled)
            streamingEngine.setFaceBlurEnabled(enabled)
        }
    }

    /**
     * Setzt den P2b-Toggle „Ganzbild verpixeln“: persistiert und sofort an
     * die Engine. Die Engine lehnt diesen Toggle nie ab (reiner Uniform-
     * Zustand, wirksam ab dem nächsten Frame der Privacy-Kette).
     */
    fun setFullFrameBlurEnabled(enabled: Boolean) {
        viewModelScope.launch {
            zoneRepository.setFullFrameBlurEnabled(enabled)
            streamingEngine.setFullFramePrivacy(enabled)
        }
    }

    /**
     * Setzt den P4.1-Toggle „Umgebung verpixeln“: persistiert und sofort an
     * die Engine. Die Engine erzeugt die Maske beim Einschalten und reicht sie
     * framesynchron an den Render; beim Ausschalten bleibt die letzte Maske
     * liegen, wirksam ist nur das Flag.
     */
    fun setEnvironmentBlurEnabled(enabled: Boolean) {
        viewModelScope.launch {
            zoneRepository.setEnvironmentBlurEnabled(enabled)
            streamingEngine.setEnvironmentBlur(enabled)
        }
    }

    /**
     * Ersetzt die manuellen Zonen (Zonen-Editor): persistiert und wendet sie
     * sofort an — die Engine mappt sie framesynchron auf die Ellipsen-Uniforms.
     */
    fun savePrivacyZones(zones: List<PrivacyZone>) {
        viewModelScope.launch {
            zoneRepository.setZones(zones)
            streamingEngine.setPrivacyZones(zones)
        }
    }
}

/** Engine-Quelle → Szenen-Quelle (das Domain-Modul kennt die Engine nicht). */
private fun VideoSourceKind.toSceneVideoSource(): SceneVideoSource = when (this) {
    VideoSourceKind.CAMERA -> SceneVideoSource.CAMERA
    VideoSourceKind.SCREEN_CAPTURE -> SceneVideoSource.SCREEN_CAPTURE
    VideoSourceKind.REPLAY -> SceneVideoSource.REPLAY
    // S3 (Video-Player) speichert keine Content-Uris in Szenen — Fallback auf Kamera.
    VideoSourceKind.VIDEO_PLAYER -> SceneVideoSource.CAMERA
    VideoSourceKind.UVC -> SceneVideoSource.CAMERA
}

/**
 * Baut die vollständige RTMP-URL aus URL + Stream-Key.
 *
 * Der Key wird nur angehängt, wenn er nicht bereits das letzte Pfadsegment der
 * URL ist (manche Plattformen liefern die komplette URL inkl. Key). Eine leere
 * URL ergibt `null`, damit der Aufrufer einen Fehler anzeigen kann.
 *
 * Bei [useTls] = true wird `rtmp://` automatisch auf `rtmps://` umgeschrieben
 * (RTMP über TLS). Die RootEncoder-Library erkennt `rtmps://` am Scheme und
 * aktiviert TLS selbst (verifiziert an RootEncoder 2.7.5: `tlsEnabled` wird
 * gesetzt, wenn das Scheme auf `s` endet; Default-Port ist dann 443 statt 1935).
 * Ein explizit gesetzter Standard-RTMP-Port (1935) wird deshalb auf 443
 * umgeschrieben — ein eigener TLS-Port (z. B. 8443) bleibt erhalten.
 * URLs, die bereits ein sicheres Scheme haben (`rtmps`/`rtmpt`/`rtmpts`/`srt`),
 * bleiben unverändert.
 */
internal fun buildStreamUrl(streamUrl: String, streamKey: String, useTls: Boolean = false): String? {
    var url = streamUrl.trim()
    if (url.isEmpty()) return null
    if (useTls && url.startsWith("rtmp://")) {
        url = "rtmps://" + url.removePrefix("rtmp://")
        // RootEncoder nutzt bei TLS standardmäßig Port 443. Einen expliziten
        // Standard-RTMP-Port (1935) auf 443 umschreiben, sonst würde TLS auf
        // dem falschen Port versuchen. Eigene Ports (z. B. 8443) bleiben.
        url = normalizeTlsPort(url)
    }
    val key = streamKey.trim()
    if (key.isEmpty() || url.endsWith(key) || url.endsWith("/$key")) return url
    val separator = if (url.endsWith("/")) "" else "/"
    return url + separator + key
}

/**
 * Schreibt einen expliziten Standard-RTMP-Port `:1935` direkt nach dem Host
 * auf `:443` um (für rtmps). Eigene Ports (z. B. `:8443`) bleiben unverändert.
 * Reine String-Logik ohne Regex, damit die Escapes nicht ins Rutschen kommen.
 */
private fun normalizeTlsPort(url: String): String {
    val afterScheme = url.substringAfter("rtmps://", missingDelimiterValue = "")
    if (afterScheme.isEmpty()) return url
    val authority = afterScheme.substringBefore("/").substringBefore("?")
    if (!authority.endsWith(":1935")) return url
    val host = authority.removeSuffix(":1935")
    val rest = afterScheme.removePrefix(authority)
    return "rtmps://$host:443$rest"
}
