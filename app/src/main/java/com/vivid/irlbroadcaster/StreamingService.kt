package com.vivid.irlbroadcaster

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.vivid.R
import com.vivid.core.data.AudioChainIssue
import com.vivid.core.data.AudioChainRepository
import com.vivid.core.data.MicBypassReason
import com.vivid.core.data.SceneSourceType
import com.vivid.feature.chat.bot.ChatBotController
import com.vivid.feature.streaming.MicSilenceWatchdog
import com.vivid.feature.streaming.ReplayState
import com.vivid.feature.streaming.StreamTargetStatus
import com.vivid.feature.streaming.StreamingEngine
import com.vivid.feature.streaming.StreamingState
import com.vivid.feature.streaming.source.VideoSourceKind
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.Locale
import javax.inject.Inject

/**
 * Hält den Livestream am Leben, wenn die App im Hintergrund ist:
 *
 * - **Foreground-Service** → der Prozess wird nicht als Kandidat für den
 *   Low-Memory-Killer eingestuft, solange der Stream läuft.
 * - **PARTIAL_WAKE_LOCK** → CPU bleibt auch bei ausgeschaltetem Display aktiv.
 * - **Persistente Notification** mit Stop-Aktion, aktualisiert auf den
 *   Engine-Status (Preparing → Streaming/Failed).
 *
 * Der Service ist bewusst dünn: Die gemeinsame Startvorbereitung baut die URLs und
 * per Intent-Extra übergeben, der eigentliche Stream läuft über die Singleton-
 * [StreamingEngine] (gleiche Instanz wie im UI).
 *
 * Einschränkung: Die Kamera-Preview wird von der Activity erzeugt. Wenn die
 * Activity zerstört wird (z. B. Wischen aus den Recents), stirbt auch die
 * Preview-Surface und damit der Stream — im reinen Hintergrund-Fall
 * (Home-Taste, Bildschirm aus) bleibt er aktiv.
 */
@AndroidEntryPoint
class StreamingService : Service() {

    @Inject
    lateinit var streamingEngine: StreamingEngine

    @Inject
    lateinit var chatBotController: ChatBotController

    @Inject
    lateinit var audioChainRepository: AudioChainRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var wakeLock: PowerManager.WakeLock? = null
    private var stopped = false
    private var stateJob: Job? = null
    private var projectionJob: Job? = null
    private var audioChainJob: Job? = null
    private var micSilenceJob: Job? = null
    private var healthTickerJob: Job? = null
    private var micSilenceAlerting = false
    private var pendingProjection = false

    internal var micSilenceWatchdog: MicSilenceWatchdog = MicSilenceWatchdog()
    internal var micSilenceClock: () -> Long = { SystemClock.elapsedRealtime() }
    internal var notificationGate: NotificationUpdateGate = NotificationUpdateGate()
    internal var notificationClock: () -> Long = { SystemClock.elapsedRealtime() }
    internal var dataMeter: StreamDataMeter = StreamDataMeter {
        TrafficStats.getUidTxBytes(Process.myUid())
    }
    internal var connectionTypeProvider: () -> NotificationConnectionType = ::readConnectionType

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (::audioChainRepository.isInitialized) {
            audioChainJob = serviceScope.launch {
                audioChainRepository.state.collect { state ->
                    streamingEngine.configureAudioChain(
                        state.document,
                        if (state.issue == AudioChainIssue.FUTURE_SCHEMA) MicBypassReason.UNSUPPORTED_SCHEMA else null,
                    )
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val urls = intent
            ?.getStringArrayListExtra(StreamingServiceSupport.EXTRA_STREAM_URLS)
            ?.orEmpty()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        // #493 (Sentry VIVID-5X): die beiden Actions, die über
        // startForegroundService() ankommen, müssen innerhalb von 5 s ein
        // startForeground() sehen — sonst beendet AMS den Prozess mit
        // "did not then call Service.startForeground()". Der Foreground-Start
        // steht deshalb VOR jeder weiteren Auswertung: vor der Prüfung der
        // Stream-Ziele, vor dem MediaProjection-Consent und vor jedem
        // Engine-Aufruf (initializeCamera()/startStream()). Die Notification ist
        // dabei die Start-Notification: der Engine-Zustand ist an dieser Stelle
        // Idle, und notificationTitleRes/TextRes bilden Idle auf die
        // "wird vorbereitet"-Texte ab — die Anzeige hängt also nicht davon ab,
        // dass die Vorbereitung vorher schon Preparing gesetzt hat.
        //
        // Ein Start ohne Ziel beendet sich selbst; die Prüfung ist rein
        // speicherintern und steht deshalb vor dem Foreground-Start — sie
        // erspart eine Notification, die sofort wieder zurückgenommen würde.
        if (action == StreamingServiceSupport.ACTION_START_STREAM && urls.isEmpty()) {
            Timber.w("StreamingService: START without stream target - stopping")
            stopSelf()
            return START_NOT_STICKY
        }

        if (StreamingServiceSupport.requiresForegroundStart(action)) {
            val starting = action == StreamingServiceSupport.ACTION_START_STREAM
            val foreground = startAsForeground(
                // Ein fehlgeschlagener Consent darf einen laufenden Stream nicht
                // abräumen; ein fehlgeschlagener Streamstart muss es.
                stopOnFailure = starting || wakeLock?.isHeld != true,
                projectionGrant = !starting,
            )
            if (!foreground) {
                // Ohne laufenden Foreground-Service startet kein Stream: der
                // mediaProjection-Typ fehlt (VIVID-39/#221) und jede Projektion
                // danach stirbt — früher als AMS-"Unable to start service"
                // sichtbar (#327).
                if (starting) streamingEngine.reportStreamStartFailure()
                return START_NOT_STICKY
            }
        }

        when (action) {
            StreamingServiceSupport.ACTION_START_STREAM -> {
                // VIVID-39 (#221) + #327: Hier landen sowohl die
                // SecurityException (MediaProjection ohne FGS-Typ/ohne gültiges
                // Token) als auch RuntimeException aus der RootEncoder-Vorbereitung.
                // Ungetragen killt sie den Prozess und AMS meldet "Unable to start
                // service"; der Guard schreibt den Fehler stattdessen in den
                // Engine-Zustand (UI sieht Failed) und der Service räumt auf.
                val started = StreamingServiceSupport.guardStreamStart(
                    log = { Timber.w(it, "StreamingService: failed to start stream") },
                    start = {
                        if (streamingEngine.activeSourceKind.value == VideoSourceKind.CAMERA) {
                            streamingEngine.initializeCamera()
                        }
                        streamingEngine.startStream(urls)
                    },
                    onFailure = { streamingEngine.reportStreamStartFailure() },
                )
                if (!started) {
                    teardown()
                    return START_NOT_STICKY
                }
                chatBotController.onStreamStarted()
                notificationGate.reset()
                dataMeter.restart()
                observeStreamState()
                observeMicSilence()
                scheduleStartupWatchdog()
            }

            StreamingServiceSupport.ACTION_GRANT_SCENE_PROJECTION -> acceptSceneProjection(intent)

            StreamingServiceSupport.ACTION_STOP_STREAM -> stopStreaming()

            // Prozess-Neustart ohne Intent: nur weiterlaufen, wenn wirklich gestreamt wird.
            else -> {
                if (streamingEngine.streamingState.value !is StreamingState.Streaming && !streamingEngine.sceneProjectionActive.value) {
                    chatBotController.onStreamStopped()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Consent is consumed only after the mediaProjection foreground type is active. */
    private fun acceptSceneProjection(intent: Intent) {
        val sourceId = intent.getStringExtra(StreamingServiceSupport.EXTRA_SCENE_SOURCE_ID)
        val result = intent.getIntExtra(StreamingServiceSupport.EXTRA_PROJECTION_RESULT, android.app.Activity.RESULT_CANCELED)
        val data = androidx.core.content.IntentCompat.getParcelableExtra(
            intent,
            StreamingServiceSupport.EXTRA_PROJECTION_DATA,
            Intent::class.java,
        )
        if (sourceId == null || data == null || result != android.app.Activity.RESULT_OK ||
            streamingEngine.sceneComposition.value?.sources?.none {
                it.id == sourceId && it.type == SceneSourceType.SCREEN_CAPTURE
            } != false
        ) {
            if (!streamingEngine.sceneProjectionActive.value && streamingEngine.streamingState.value is StreamingState.Idle) stopService()
            return
        }
        pendingProjection = true
        try {
            // Der Foreground-Start (inkl. mediaProjection-Typ) ist bereits in
            // onStartCommand erfolgt — hier wird nur noch der Consent verbraucht.
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            val projection = manager.getMediaProjection(result, data)
                ?: error("MediaProjection consent produced no grant")
            streamingEngine.grantSceneProjection(sourceId, projection)
        } catch (failure: RuntimeException) {
            Timber.w(failure, "StreamingService: scene capture authorization failed")
        } finally {
            pendingProjection = false
            observeSceneProjection()
        }
    }

    private fun observeSceneProjection() {
        projectionJob?.cancel()
        projectionJob = serviceScope.launch {
            combine(
                streamingEngine.sceneProjectionActive, streamingEngine.streamingState,
                streamingEngine.replayState, streamingEngine.micAudioState,
            ) { projection, stream, replay, _ -> Triple(projection, stream, replay) }
                .collect { (projection, stream, replay) ->
                    if (!projection && stream is StreamingState.Idle && replay !is ReplayState.Recording) {
                        stopService()
                    } else {
                        updateNotification(stream)
                    }
                }
        }
    }

    /**
     * Startet den Service als Foreground mit persistenter Notification + WakeLock.
     *
     * Die FGS-Typen microphone/camera erfordern ab Android 14/15 die jeweilige
     * Runtime-Permission (RECORD_AUDIO/CAMERA) — ohne sie crasht startForeground()
     * mit SecurityException. Der Go-Live-Flow fragt die Berechtigungen zwar vorher
     * an, aber als Defense-in-Depth (z. B. Revoke in den Einstellungen während die
     * App im Hintergrund ist) werden die Typen nur mit erteilter Berechtigung gesetzt
     * und ein fehlgeschlagener Start beendet den Service sauber statt zu crashen.
     *
     * @return true, wenn der Foreground-Zustand steht. false heißt: kein Stream
     *   starten (das Flag/der Typ ist nicht durchsetzbar, jede Projektion würde
     *   ohnehin scheitern) — der Aufrufer meldet den Fehler und beendet sich.
     */
    private fun startAsForeground(
        stopOnFailure: Boolean = true,
        projectionGrant: Boolean = false,
    ): Boolean {
        createNotificationChannel()
        val type = foregroundServiceType(projectionGrant)
        // API 34+: Ist der Manifest-Typ-FGS deklariert, darf startForeground() nicht
        // mit Type 0 aufgerufen werden (MissingForegroundServiceTypeException).
        // Ohne jede erteilte FGS-Berechtigung gar nicht erst starten.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && type == 0) {
            Timber.w("StreamingService: FGS type permissions missing - stream not started")
            if (stopOnFailure) teardown()
            return false
        }
        val notification = buildNotification(streamingEngine.streamingState.value)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(StreamingServiceSupport.NOTIFICATION_ID, notification, type)
            } else {
                startForeground(StreamingServiceSupport.NOTIFICATION_ID, notification)
            }
            stopped = false
            acquireWakeLock()
            true
        } catch (e: SecurityException) {
            // z. B. RECORD_AUDIO/CAMERA zwischen Go-Live und Start entzogen.
            Timber.w(e, "StreamingService: startForeground denied (FGS type permission?)")
            if (stopOnFailure) teardown()
            false
        }
    }

    /**
     * FGS-Typ für Kamera + Mikrofon, abhängig von der erteilten Runtime-Permission:
     * - microphone: Android 14+ verlangt RECORD_AUDIO (vorher bedingungslos)
     * - camera: Android 14+ verlangt CAMERA (vorher bedingungslos)
     * - mediaProjection: nur bei aktiver Screen-Capture-Quelle (VIVID-39, #221);
     *   die Permission ist normal (Installzeit), die Entscheidung hängt an der
     *   aktiven Videoquelle (siehe [StreamingServiceSupport.requiresMediaProjectionFgs]).
     * Auf älteren Plattformen sind die Bits unkritisch und werden immer gesetzt.
     */
    private fun foregroundServiceType(projectionGrant: Boolean = false): Int {
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 11–13: Typ unkritisch (keine Runtime-Permission-Pflicht).
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (hasPermission(Manifest.permission.CAMERA)) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        // VIVID-39 (#221): Die Screen-Capture-Quelle streamt über
        // MediaProjection.createVirtualDisplay() — Android 14+ verlangt dafür
        // einen laufenden FGS vom Typ mediaProjection (sonst SecurityException,
        // die den Service als "Unable to start service" crasht).
        // FOREGROUND_SERVICE_MEDIA_PROJECTION ist eine normale Permission
        // (Installzeit erteilt) — kein Runtime-Check wie bei camera/microphone.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            StreamingServiceSupport.requiresMediaProjectionFgs(
                if (streamingEngine.sceneComposition.value == null) streamingEngine.activeSourceKind.value else VideoSourceKind.CAMERA,
                projectionGrant || pendingProjection || streamingEngine.sceneProjectionForegroundRequired(),
            )
        ) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        return type
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /** Aktualisiert die Notification, sobald sich der Engine-Status ändert. */
    private fun observeStreamState() {
        stateJob?.cancel()
        stateJob = serviceScope.launch {
            var previous: StreamingState = StreamingState.Idle
            combine(
                streamingEngine.streamingState,
                streamingEngine.micAudioState,
                streamingEngine.targetStates,
            ) { state, _, targets -> state to targets }
                .collect { (state, _) ->
                    // A new live phase starts a fresh data figure (#485).
                    if (state is StreamingState.Streaming && previous !is StreamingState.Streaming) {
                        dataMeter.restart()
                        notificationGate.reset()
                    }
                    // Remote-Controlled-Stopp (z. B. Web-Remote-Control / OBS) beendet den Service.
                    if (state is StreamingState.Idle && previous !is StreamingState.Idle && !stopped) {
                        // Preview capture may keep the service alive after a remote stream stop.
                        // The chat bot still follows the stream, rather than the capture grant.
                        chatBotController.onStreamStopped()
                        if (streamingEngine.sceneProjectionActive.value) {
                            updateNotification(state)
                        } else {
                            stopService()
                        }
                    } else {
                        updateNotification(state)
                    }
                    previous = state
                }
        }
        // Periodic refresh for bitrate and data usage; the gate still coalesces updates.
        healthTickerJob?.cancel()
        healthTickerJob = serviceScope.launch {
            while (isActive) {
                delay(NotificationHealth.UPDATE_INTERVAL_MS)
                updateNotification(streamingEngine.streamingState.value)
            }
        }
    }

    private fun readConnectionType(): NotificationConnectionType = runCatching {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching NotificationConnectionType.UNKNOWN
        val network = manager.activeNetwork ?: return@runCatching NotificationConnectionType.UNKNOWN
        val capabilities = manager.getNetworkCapabilities(network)
            ?: return@runCatching NotificationConnectionType.UNKNOWN
        when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NotificationConnectionType.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NotificationConnectionType.MOBILE
            else -> NotificationConnectionType.OTHER
        }
    }.getOrDefault(NotificationConnectionType.UNKNOWN)

    /**
     * Polls the microphone state while the service is alive. The watchdog is a
     * pure state machine; polling ensures the 10 s timer still advances when a
     * silent microphone emits no new distinct [com.vivid.core.data.MicAudioState].
     */
    private fun observeMicSilence() {
        micSilenceJob?.cancel()
        micSilenceWatchdog.reset()
        if (micSilenceAlerting) {
            micSilenceAlerting = false
            clearMicSilenceNotification()
        }
        micSilenceJob = serviceScope.launch {
            while (isActive) {
                evaluateMicSilence()
                delay(MIC_SILENCE_POLL_MS)
            }
        }
    }

    private fun evaluateMicSilence() {
        val alerting = micSilenceWatchdog.update(
            streamingEngine.streamingState.value,
            streamingEngine.micAudioState.value,
            micSilenceClock(),
        )
        if (alerting == micSilenceAlerting) return
        micSilenceAlerting = alerting
        if (alerting) showMicSilenceNotification() else clearMicSilenceNotification()
    }

    private fun showMicSilenceNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        createMicSilenceNotificationChannel()
        val contentIntent = PendingIntent.getActivity(
            this,
            3,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = getString(R.string.notif_mic_silence_text)
        val notification = NotificationCompat.Builder(this, StreamingServiceSupport.MIC_SILENCE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_mic_silence_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        NotificationManagerCompat.from(this)
            .notify(StreamingServiceSupport.MIC_SILENCE_NOTIFICATION_ID, notification)
    }

    private fun clearMicSilenceNotification() {
        NotificationManagerCompat.from(this)
            .cancel(StreamingServiceSupport.MIC_SILENCE_NOTIFICATION_ID)
    }

    private fun stopMicSilenceWatchdog() {
        micSilenceJob?.cancel()
        micSilenceJob = null
        micSilenceWatchdog.reset()
        micSilenceAlerting = false
        clearMicSilenceNotification()
    }

    /** Aktualisiert die bereits gezeigte Notification mit dem neuen Status. */
    private fun updateNotification(state: StreamingState) {
        // Auf Android 13+ braucht notify() die POST_NOTIFICATIONS-Berechtigung
        // (auf Android ≤12 existiert sie nicht — der Guard greift dort gar nicht).
        // startForeground() selbst ist davon ausgenommen (FGS-Notification erscheint
        // auch ohne die Berechtigung); nur dieses Update hier wird übersprungen,
        // falls der Nutzer die Berechtigung verweigert hat.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val content = notificationContent(state)
        val key = NotificationUpdateGate.Key(
            title = content.title,
            stateKey = content.stateKey,
            muted = content.muted,
            statuses = content.statuses,
        )
        val fingerprint = content.title + "\n" + content.text + "\n" + content.bigText
        if (!notificationGate.shouldEmit(key, fingerprint, notificationClock())) return
        NotificationManagerCompat.from(this)
            .notify(StreamingServiceSupport.NOTIFICATION_ID, buildNotification(state, content))
    }

    /**
     * Falls der Start nicht gegriffen hat (z. B. Kamera nicht initialisiert), soll
     * der Service nicht endlos mit „Vorbereitung"-Notification hängen bleiben.
     */
    private fun scheduleStartupWatchdog() {
        serviceScope.launch {
            delay(15_000)
            if (streamingEngine.streamingState.value is StreamingState.Idle && !stopped && !streamingEngine.sceneProjectionActive.value) {
                Timber.w("StreamingService: no stream start after 15s - stopping")
                stopService()
            }
        }
    }

    private fun stopStreaming() {
        stopped = true
        streamingEngine.stopStream()
        teardown()
    }

    /** Beendet den Foreground-Zustand, gibt WakeLock frei und stoppt den Service. */
    private fun stopService() {
        stopped = true
        teardown()
    }

    private fun teardown() {
        projectionJob?.cancel()
        projectionJob = null
        healthTickerJob?.cancel()
        healthTickerJob = null
        notificationGate.reset()
        audioChainJob?.cancel()
        audioChainJob = null
        stopMicSilenceWatchdog()
        streamingEngine.stopSceneProjections()
        stateJob?.cancel()
        stateJob = null
        chatBotController.onStreamStopped()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        healthTickerJob?.cancel()
        healthTickerJob = null
        audioChainJob?.cancel()
        audioChainJob = null
        stopMicSilenceWatchdog()
        streamingEngine.stopSceneProjections()
        serviceScope.cancel()
        chatBotController.onStreamStopped()
        releaseWakeLock()
        super.onDestroy()
    }

    // Bewusst KEIN Timeout: Die Freigabe ist an den Stream-Lifecycle gebunden
    // (teardown()/onDestroy()); ein künstliches Timeout würde bei Langzeit-Streams
    // mitten im Stream verfallen → CPU-Schlaf → Aussetzer. Das OS gibt den
    // WakeLock bei Prozess-Tod automatisch frei.
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Vivid:Streaming",
        ).apply {
            // Kein künstliches Timeout: Die Freigabe ist an den Stream-Lifecycle
            // gebunden (teardown()/onDestroy()), und das OS gibt den WakeLock
            // automatisch frei, wenn der Prozess stirbt. Ein Timeout würde bei
            // Streams über 6h mitten im Stream verfallen → CPU-Schlaf → Aussetzer.
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            StreamingServiceSupport.CHANNEL_ID,
            getString(StreamingServiceSupport.CHANNEL_NAME_RES),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        createMicSilenceNotificationChannel()
    }

    private fun createMicSilenceNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            StreamingServiceSupport.MIC_SILENCE_CHANNEL_ID,
            getString(StreamingServiceSupport.MIC_SILENCE_CHANNEL_NAME_RES),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = getString(R.string.notif_channel_mic_silence_desc)
            setShowBadge(true)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private data class NotificationContent(
        val title: String,
        val text: String,
        val bigText: String,
        val muted: Boolean,
        val statuses: List<StreamTargetStatus>,
        val stateKey: String,
    )

    private fun notificationContent(state: StreamingState): NotificationContent {
        // notif_text_failed enthält einen %1$s-Platzhalter für die technische
        // Fehlerursache; bei anderen Stati werden die überzähligen Argumente
        // von String.format ignoriert.
        val failureReason = StreamingServiceSupport.failureText(state, ::getString)
        val previewCapture = state is StreamingState.Idle && (pendingProjection || streamingEngine.sceneProjectionActive.value)
        val baseText = getString(if (previewCapture) R.string.notif_scene_capture_text else StreamingServiceSupport.notificationTextRes(state), failureReason)
        val title = getString(if (previewCapture) R.string.notif_scene_capture_title else StreamingServiceSupport.notificationTitleRes(state))
        val muted = streamingEngine.micAudioState.value.muted
        val targets = streamingEngine.targetStates.value
        val locale = resources.configuration.locales[0] ?: Locale.getDefault()
        val resolve: NotificationStringResolver = { id, args ->
            if (args.isEmpty()) getString(id) else getString(id, *args)
        }
        val healthSummary = if (state is StreamingState.Streaming) {
            NotificationHealth.summaryLine(targets, locale, resolve)
        } else {
            null
        }
        val visibleBase = healthSummary ?: baseText
        val contentText = if (muted) {
            visibleBase + " · " + getString(R.string.notif_mic_muted)
        } else {
            visibleBase
        }
        val expanded = NotificationHealth.expandedLines(
            states = targets,
            dataBytes = dataMeter.sample(),
            connectionType = connectionTypeProvider(),
            locale = locale,
            resolve = resolve,
        )
        val bigText = when {
            expanded.isEmpty() -> contentText
            state is StreamingState.Streaming -> expanded.joinToString("\n")
            else -> (listOf(baseText) + expanded).joinToString("\n")
        }
        val stateKey = if (previewCapture) {
            "scene_capture"
        } else {
            StreamingServiceSupport.notificationTextRes(state).toString() + "|" + failureReason
        }
        return NotificationContent(
            title = title,
            text = contentText,
            bigText = bigText,
            muted = muted,
            statuses = targets.map { it.status },
            stateKey = stateKey,
        )
    }

    private fun buildNotification(state: StreamingState): Notification =
        buildNotification(state, notificationContent(state))

    private fun buildNotification(state: StreamingState, content: NotificationContent): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StreamingService::class.java)
                .setAction(StreamingServiceSupport.ACTION_STOP_STREAM),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, StreamingServiceSupport.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.bigText))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply {
                if (StreamingServiceSupport.showStopAction(state) || pendingProjection || streamingEngine.sceneProjectionActive.value) {
                    addAction(
                        NotificationCompat.Action.Builder(
                            android.R.drawable.ic_media_pause,
                            getString(R.string.notif_stop_action),
                            stopIntent,
                        ).build(),
                    )
                }
            }
            .build()
    }

    companion object {
        private const val MIC_SILENCE_POLL_MS = 500L

        fun grantSceneProjection(context: Context, sourceId: String, resultCode: Int, data: Intent) {
            val intent = Intent(context, StreamingService::class.java)
                .setAction(StreamingServiceSupport.ACTION_GRANT_SCENE_PROJECTION)
                .putExtra(StreamingServiceSupport.EXTRA_SCENE_SOURCE_ID, sourceId)
                .putExtra(StreamingServiceSupport.EXTRA_PROJECTION_RESULT, resultCode)
                .putExtra(StreamingServiceSupport.EXTRA_PROJECTION_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Startet den Service und streamt die [urls] (aus dem Vordergrund aufrufen). */
        fun start(context: Context, urls: List<String>) {
            val intent = Intent(context, StreamingService::class.java)
                .setAction(StreamingServiceSupport.ACTION_START_STREAM)
                .putStringArrayListExtra(StreamingServiceSupport.EXTRA_STREAM_URLS, ArrayList(urls))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Stoppt den Service (und damit den Stream). */
        fun stop(context: Context) {
            val intent = Intent(context, StreamingService::class.java)
                .setAction(StreamingServiceSupport.ACTION_STOP_STREAM)
            context.startService(intent)
        }
    }
}
