package com.vivid.core.network.obs

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.vivid.core.network.obs.requests.CreateInput
import com.vivid.core.network.obs.requests.CreateScene
import com.vivid.core.network.obs.requests.GetCurrentProgramScene
import com.vivid.core.network.obs.requests.GetInputList
import com.vivid.core.network.obs.requests.GetInputMute
import com.vivid.core.network.obs.requests.GetInputSettings
import com.vivid.core.network.obs.requests.GetSceneList
import com.vivid.core.network.obs.requests.GetVersion
import com.vivid.core.network.obs.requests.Request
import com.vivid.core.network.obs.requests.RequestType
import com.vivid.core.network.obs.requests.SetCurrentProgramScene
import com.vivid.core.network.obs.requests.SetInputAudioSyncOffset
import com.vivid.core.network.obs.requests.SetInputMute
import com.vivid.core.network.obs.requests.SetInputSettings
import com.vivid.core.network.obs.requests.TakeSourceScreenshot
import com.vivid.core.network.obs.requests.ToggleInputMute
import com.vivid.core.network.obs.security.AuthenticationChallenge
import com.vivid.core.network.obs.security.AuthenticationResponse
import com.vivid.core.network.obs.security.generateAuthenticationString
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OBSWebSocketClient @Inject constructor(
    private val httpClient: HttpClient,
    private val gson: Gson,
) {
    companion object {
        private const val OUTPUT_ACTIVE = "outputActive"
        private const val CURRENT_PROGRAM_SCENE_NAME = "currentProgramSceneName"

        // General (1), Scenes (4), Inputs (8), Outputs (64), InputVolumeMeters (8192).
        const val EVENT_SUBSCRIPTION_MASK = 8192 + 64 + 8 + 4 + 1

        /** Ziel-URL des OBS-WebSocket (eine Quelle für Produktion und Tests). */
        internal fun buildObsWebSocketUrl(ip: String, port: Int, useTls: Boolean): String =
            (if (useTls) "wss" else "ws") + "://" + ip + ":" + port
    }

    // Transport-Scope: Die OBS-Verbindung läuft bewusst über Ktor CIO (eigene
    // Sockets) statt über den Java-HTTP-Stack. Hintergrund (Issue #226, Sentry
    // VIVID-M): ws:// zu IP-Hosts fällt unter die Cleartext-Sperre der
    // Network-Security-Config (und schon unter die Plattform-Default bei
    // targetSdk >= 28) — der HTTP-Stack wirft dann UnknownServiceException.
    // OBS im eigenen LAN ist kein HTTP-Cleartext-Fall: Der Nutzer steuert
    // seinen eigenen Rechner; die NSC bleibt deshalb strikt und der Transport
    // geht — wie RTMP/RTMPS — über eigene Sockets. wss:// bleibt via useTls
    // wählbar.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Verbindungsgeneration: Jedes connect()/disconnect() erhöht den Zähler,
     * damit veraltete Verbindungskoroutinen (z. B. ein spaet onFailure) nicht
     * den Zustand einer neueren Verbindung zuruecksetzen.
     */
    private val generation = AtomicInteger(0)

    private val requestIdCounter = AtomicInteger(1)
    private val pending = ConcurrentHashMap<String, PendingRequest>()

    data class ConfirmedReply(val ok: Boolean, val active: Boolean?, val image: String?)
    data class OutputStatus(val streaming: Boolean? = null, val recording: Boolean? = null)
    private data class PendingRequest(
        val body: Request,
        val type: RequestType,
        val reply: CompletableDeferred<ConfirmedReply?> = CompletableDeferred(),
    )

    private var connectionJob: Job? = null

    @Volatile private var session: DefaultClientWebSocketSession? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _inputs = MutableStateFlow<List<String>>(emptyList())
    val inputs: StateFlow<List<String>> = _inputs.asStateFlow()

    private val _muteStates = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val muteStates: StateFlow<Map<String, Boolean>> = _muteStates.asStateFlow()

    private val _audioLevels = MutableStateFlow<Map<String, Float>>(emptyMap())
    val audioLevels: StateFlow<Map<String, Float>> = _audioLevels.asStateFlow()

    private val _syncOffsets = MutableStateFlow<Map<String, Long>>(emptyMap())
    val syncOffsets: StateFlow<Map<String, Long>> = _syncOffsets.asStateFlow()

    private val _scenes = MutableStateFlow<List<String>>(emptyList())
    val scenes: StateFlow<List<String>> = _scenes.asStateFlow()

    private val _currentProgramScene = MutableStateFlow<String?>(null)
    val currentProgramScene: StateFlow<String?> = _currentProgramScene.asStateFlow()

    private val _snapshot = MutableStateFlow<ByteArray?>(null)
    val snapshot: StateFlow<ByteArray?> = _snapshot.asStateFlow()
    private val _outputs = MutableStateFlow(OutputStatus())
    val outputs: StateFlow<OutputStatus> = _outputs.asStateFlow()

    /**
     * Verbindet mit OBS. Standard ist [useTls] = false → `ws://` (OBS Studio
     * liefert ohne TLS-Konfiguration nur Klartext-WebSockets auf Port 4455).
     * Für Remote-Verbindungen mit TLS kann [useTls] auf true gesetzt werden → `wss://`.
     *
     * Der Transport läuft über Ktor CIO WebSockets (siehe Scope-Kommentar oben):
     * Echte Sockets statt des von der Network-Security-Config regulierten
     * Java-HTTP-Stacks. Die Methode ist nicht-blockierend — Verbindungsfehler
     * landen gefangen im Log und setzen die Flows zurück (fehlertoleranter
     * Vertrag, kein Throw).
     */
    fun connect(password: String, ip: String, port: Int, useTls: Boolean = false) {
        disconnect()
        val generationNow = generation.get()
        val url = buildObsWebSocketUrl(ip, port, useTls)
        connectionJob = scope.launch { runConnection(url, password, generationNow) }
    }

    private suspend fun runConnection(url: String, password: String, expectedGeneration: Int) {
        try {
            httpClient.webSocket(urlString = url) { receiveMessages(password, expectedGeneration) }
        } catch (failure: Throwable) {
            reportConnectionFailure(failure, expectedGeneration)
        } finally {
            if (generation.get() == expectedGeneration) {
                session = null
                _isConnected.value = false
                resetState()
            }
        }
    }

    private fun reportConnectionFailure(failure: Throwable, expectedGeneration: Int) {
        if (failure !is CancellationException && generation.get() == expectedGeneration) {
            Timber.w(failure, "OBS WebSocket failure")
        }
    }

    private suspend fun DefaultClientWebSocketSession.receiveMessages(password: String, expectedGeneration: Int) {
        if (generation.get() != expectedGeneration) return
        session = this
        for (frame in incoming) {
            if (generation.get() != expectedGeneration) break
            if (frame is Frame.Text) handleMessage(frame.readText(), password)
        }
    }

    /**
     * Beendet den Transport-Scope vollstaendig (Disconnect + Scope-Cancel).
     * Fuer Tests und aufräumende Hosts: Der Client ist als @Singleton
     * lebenslang, aber Nicht-Daemon-Threads (Ktor-Engine, Scope-Koroutinen)
     * dürfen JVM-Exits nicht blockieren (Gradle-Test-Worker-Hang, Issue #226).
     */
    internal fun shutdown() {
        disconnect()
        scope.cancel()
    }

    fun disconnect() {
        generation.incrementAndGet()
        val job = connectionJob
        val sessionNow = session
        connectionJob = null
        session = null
        _isConnected.value = false
        resetState()
        // Höfliches Close best-effentlicht NACH dem synchronen State-Reset und
        // VOR dem Job-Cancel: Der Close-Frame muss den Transport erreichen,
        // bevor die Coroutine ihn mitreißen würde. Das Cancellation des
        // Verbindungsjobs schließt den Socket in jedem Fall (Ktor räumt bei
        // Coroutine-Ende den Transport ab).
        scope.launch {
            if (sessionNow != null) {
                runCatching {
                    withTimeout(500) {
                        sessionNow.close(CloseReason(CloseReason.Codes.NORMAL, "User disconnected"))
                    }
                }
            }
            job?.cancel()
        }
    }

    private fun handleMessage(message: String, password: String) {
        try {
            val opCode = gson.fromJson(message, Map::class.java)["op"] as? Double
            when (opCode?.toInt()) {
                0 -> handleHello(message, password)
                2 -> handleIdentified()
                5 -> handleEvent(message)
                7 -> handleRequestResponse(message)
            }
        } catch (e: Exception) {
            Timber.e(e, "Error parsing message")
        }
    }

    private fun handleHello(message: String, password: String) {
        val challenge = gson.fromJson(message, AuthenticationChallenge::class.java)
        val authentication = challenge.d.authentication
        if (authentication != null && password.isBlank()) {
            Timber.w("OBS Password is not set, cannot authenticate.")
            disconnect()
            return
        }
        send(
            AuthenticationResponse(
                op = 1,
                d = AuthenticationResponse.Data(
                    rpcVersion = minOf(1, challenge.d.rpcVersion),
                    authentication = authentication?.let { generateAuthenticationString(password, it.salt, it.challenge) },
                    eventSubscriptions = EVENT_SUBSCRIPTION_MASK,
                ),
            ),
        )
    }

    private fun handleIdentified() {
        _isConnected.value = true
        Timber.d("Successfully identified with OBS")
        sendRequest(GetVersion(), RequestType.GetVersion)
    }

    // Async-Events (OpCode 5): Audio-Levels, Mute- und Szenen-Änderungen.
    // Die übrigen Zustände (Inputs, Sync-Offset, Snapshot) werden via
    // Request-/Response zyklisch aufgefrischt.
    private fun handleEvent(message: String) {
        val d = gson.fromJson(message, JsonObject::class.java).getAsJsonObject("d")
        val eventType = d.get("eventType")?.asString ?: return
        val eventData = d.get("eventData")?.asJsonObject ?: return
        when (eventType) {
            "InputAudioLevelsChanged" -> parseAudioLevels(eventData)
            "InputMuteStateChanged" -> {
                val inputName = eventData.get("inputName")?.asString ?: return
                val inputMuted = eventData.get("inputMuted")?.asBoolean ?: return
                _muteStates.value = _muteStates.value + (inputName to inputMuted)
            }
            "CurrentProgramSceneChanged" -> updateProgramScene(eventData, CURRENT_PROGRAM_SCENE_NAME)
            "SceneListChanged" -> refreshScenes()
            "InputCreated", "InputRemoved", "InputNameChanged" -> refreshInputs()
            "StreamStateChanged" -> updateOutputActivity(eventData, recording = false)
            "RecordStateChanged" -> updateOutputActivity(eventData, recording = true)
        }
    }

    private fun parseAudioLevels(eventData: JsonObject) {
        val inputs = eventData.getAsJsonArray("inputs") ?: return
        val levels = mutableMapOf<String, Float>()
        inputs.forEach { element ->
            val input = element.asJsonObject
            val name = input.get("inputName")?.asString ?: return@forEach
            val dbs = input.getAsJsonArray("inputLevelsDb")
            val db = dbs?.firstOrNull()?.asFloat ?: return@forEach
            levels[name] = db
        }
        if (levels.isNotEmpty()) {
            _audioLevels.value = levels
        }
    }

    private fun handleRequestResponse(message: String) {
        val root = gson.fromJson(message, JsonObject::class.java)
        val d = root.getAsJsonObject("d")
        val status = d.getAsJsonObject("requestStatus")
        val requestType = d.get("requestType")?.asString ?: return
        val responseData = d.get("responseData")?.asJsonObject
        val confirmed = d.get("requestId")?.asString?.let { pending[it] }?.takeIf { it.type.name == requestType }
        val ok = status?.get("result")?.asBoolean == true
        if (ok) {
            responseData?.let { applyResponse(requestType, it) }
            confirmed?.let { applyConfirmedChange(it.body) }
        } else {
            Timber.w("OBS request failed: %s (%s)", requestType, status?.get("code")?.asString)
        }
        // OBS setters generally acknowledge without responseData. Publish the accepted values
        // before resuming the caller, even when an event has yet to arrive.
        confirmed?.reply?.complete(
            ConfirmedReply(
                ok,
                responseData?.get(OUTPUT_ACTIVE)?.asBoolean,
                responseData?.get("imageData")?.asString,
            ),
        )
    }

    private fun applyConfirmedChange(body: Request) {
        when (body) {
            is SetCurrentProgramScene -> _currentProgramScene.value = body.sceneName
            is SetInputMute -> _muteStates.value = _muteStates.value + (body.inputName to body.inputMuted)
            is SetInputAudioSyncOffset ->
                _syncOffsets.value = _syncOffsets.value + (body.inputName to body.inputAudioSyncOffset * 1_000_000L)
        }
    }

    private fun applyResponse(requestType: String, responseData: JsonObject) {
        when (requestType) {
            RequestType.GetInputList.name -> parseInputList(responseData)
            RequestType.GetSceneList.name -> parseSceneList(responseData)
            RequestType.GetCurrentProgramScene.name -> updateProgramScene(responseData, CURRENT_PROGRAM_SCENE_NAME)
            RequestType.GetInputMute.name, RequestType.ToggleInputMute.name -> parseInputMute(responseData)
            RequestType.SetInputMute.name -> Unit // Toggle/Get/Events halten den Flow aktuell
            RequestType.SetCurrentProgramScene.name -> updateProgramScene(responseData, "sceneName")
            RequestType.GetInputSettings.name, RequestType.SetInputSettings.name -> parseInputSettings(responseData)
            RequestType.GetSourceScreenshot.name -> parseScreenshot(responseData)
            RequestType.GetStreamStatus.name -> updateOutputActivity(responseData, recording = false)
            RequestType.GetRecordStatus.name -> updateOutputActivity(responseData, recording = true)
            RequestType.CreateScene.name, RequestType.CreateInput.name -> Unit // einmalige Aktionen
            else -> Timber.d("OBS response for unhandled requestType: $requestType")
        }
    }

    private fun updateProgramScene(data: JsonObject, field: String) {
        val scene = data.get(field)?.asString ?: return
        _currentProgramScene.value = scene
    }

    private fun updateOutputActivity(data: JsonObject, recording: Boolean) {
        val active = data.get(OUTPUT_ACTIVE)?.asBoolean ?: return
        _outputs.value = if (recording) {
            _outputs.value.copy(recording = active)
        } else {
            _outputs.value.copy(streaming = active)
        }
    }

    private fun parseInputList(responseData: JsonObject) {
        val array = responseData.getAsJsonArray("inputs") ?: return
        _inputs.value = array.mapNotNull { it.asJsonObject.get("inputName")?.asString }
    }

    private fun parseSceneList(responseData: JsonObject) {
        _currentProgramScene.value = responseData.get(CURRENT_PROGRAM_SCENE_NAME)?.asString
        val array = responseData.getAsJsonArray("scenes") ?: return
        _scenes.value = array.mapNotNull { it.asJsonObject.get("sceneName")?.asString }
    }

    private fun parseInputMute(responseData: JsonObject) {
        val inputName = responseData.get("inputName")?.asString ?: return
        val inputMuted = responseData.get("inputMuted")?.asBoolean ?: return
        _muteStates.value = _muteStates.value + (inputName to inputMuted)
    }

    private fun parseInputSettings(responseData: JsonObject) {
        val inputName = responseData.get("inputName")?.asString ?: return
        val syncOffset = responseData.getAsJsonObject("inputSettings")?.get("syncOffset")?.asLong
        if (syncOffset != null) {
            _syncOffsets.value = _syncOffsets.value + (inputName to syncOffset)
        }
    }

    private fun parseScreenshot(responseData: JsonObject) {
        val img = responseData.get("imageData")?.asString ?: run {
            Timber.w("OBS screenshot response without imageData")
            return
        }
        ObsBase64.decode(img.substringAfter(','))?.let { _snapshot.value = it }
    }

    fun sendRequest(request: Request, requestType: RequestType) {
        val requestWithId = request.toRequestWithId(
            requestId = requestIdCounter.getAndIncrement().toString(),
            requestType = requestType,
        )
        send(requestWithId)
    }

    suspend fun confirm(request: Request, type: RequestType): ConfirmedReply? {
        val connected = session ?: return null
        if (!isConnected.value) return null
        val id = requestIdCounter.getAndIncrement().toString()
        val requestState = PendingRequest(request, type)
        pending[id] = requestState
        try {
            if (session !== connected) return null
            val payload = gson.toJson(request.toRequestWithId(requestId = id, requestType = type))
            if (!connected.outgoing.trySend(Frame.Text(payload)).isSuccess) return null
            return withTimeoutOrNull(4_000) { requestState.reply.await() }
        } finally {
            pending.remove(id, requestState)
        }
    }

    // --- OBS-Steuerungs-Aktionen (PARITY Row 71) ---

    fun refreshInputs() {
        sendRequest(GetInputList(), RequestType.GetInputList)
    }

    fun refreshScenes() {
        sendRequest(GetSceneList(), RequestType.GetSceneList)
    }

    fun refreshProgramScene() {
        sendRequest(GetCurrentProgramScene(), RequestType.GetCurrentProgramScene)
    }

    fun toggleMute(inputName: String) {
        sendRequest(ToggleInputMute(inputName), RequestType.ToggleInputMute)
    }

    fun setMute(inputName: String, muted: Boolean) {
        sendRequest(SetInputMute(inputName, muted), RequestType.SetInputMute)
    }

    fun refreshSyncOffset(inputName: String) {
        sendRequest(GetInputSettings(inputName), RequestType.GetInputSettings)
    }

    fun setSyncOffset(inputName: String, syncOffsetNs: Long) {
        sendRequest(
            SetInputSettings(inputName, mapOf("syncOffset" to syncOffsetNs)),
            RequestType.SetInputSettings,
        )
    }

    fun setProgramScene(sceneName: String) {
        _currentProgramScene.value = sceneName
        sendRequest(SetCurrentProgramScene(sceneName), RequestType.SetCurrentProgramScene)
    }

    fun createScene(sceneName: String) {
        sendRequest(CreateScene(sceneName), RequestType.CreateScene)
    }

    fun createBlackoutInput(sceneName: String, inputName: String) {
        sendRequest(
            CreateInput(
                sceneName = sceneName,
                inputName = inputName,
                inputKind = "color_source_v3",
                inputSettings = mapOf("color" to 0xFF000000L),
                sceneItemEnabled = true,
            ),
            RequestType.CreateInput,
        )
    }

    fun takeScreenshot(sourceName: String, width: Int? = null, height: Int? = null) {
        sendRequest(
            TakeSourceScreenshot(sourceName = sourceName, imageFormat = "png", imageWidth = width, imageHeight = height),
            RequestType.GetSourceScreenshot,
        )
    }

    private fun resetState() {
        pending.values.forEach { it.reply.complete(null) }
        pending.clear()
        _inputs.value = emptyList()
        _muteStates.value = emptyMap()
        _audioLevels.value = emptyMap()
        _syncOffsets.value = emptyMap()
        _scenes.value = emptyList()
        _currentProgramScene.value = null
        _snapshot.value = null
        _outputs.value = OutputStatus()
    }

    private fun send(data: Any) {
        val sessionNow = session
        if (sessionNow == null) {
            Timber.w("OBS send without active session - message dropped")
            return
        }
        // Bewusst ohne Payload loggen: Nachrichten wie die Identify-Antwort
        // enthalten den aus dem Passwort abgeleiteten Auth-String.
        val result = sessionNow.outgoing.trySend(Frame.Text(gson.toJson(data)))
        if (result.isFailure) {
            Timber.w(result.exceptionOrNull(), "Error sending message")
        } else {
            Timber.d("Sent WebSocket message")
        }
    }
}
