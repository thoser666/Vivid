package com.vivid.irlbroadcaster.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Base64
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.core.net.toUri
import com.vivid.core.data.ReplayAudioMode
import com.vivid.core.data.SceneRepository
import com.vivid.core.data.SceneVideoSource
import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.WidgetType
import com.vivid.core.remote.AgentFailure
import com.vivid.core.remote.AgentParameters
import com.vivid.core.remote.StreamControl
import com.vivid.feature.streaming.ColorSpace
import com.vivid.feature.streaming.FocusMode
import com.vivid.feature.streaming.LutPreset
import com.vivid.feature.streaming.MediaMetadataReplayThumbnailStore
import com.vivid.feature.streaming.ReplayLibrary
import com.vivid.feature.streaming.ReplayState
import com.vivid.feature.streaming.StreamStartCoordinator
import com.vivid.feature.streaming.StreamingEngine
import com.vivid.feature.streaming.VideoFilter
import com.vivid.feature.streaming.replayStorage
import com.vivid.feature.streaming.scene.AutoSceneSwitcher
import com.vivid.feature.streaming.scene.SceneController
import com.vivid.feature.streaming.source.VideoSourceKind
import com.vivid.feature.streaming.startConfiguredReplay
import com.vivid.feature.widget.PomodoroWidgetManager
import com.vivid.irlbroadcaster.CrashSafeModeState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import kotlin.math.roundToInt

/** Written and read on the main dispatcher. */
internal object AgentForeground {
    private val visible = mutableSetOf<Int>()
    fun started(activityId: Int) { visible.add(activityId) }
    fun stopped(activityId: Int) { visible.remove(activityId) }
    fun allowed(): Boolean = visible.isNotEmpty() && !CrashSafeModeState.active
}

internal class AgentLive @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: SettingsRepository,
    private val scenes: SceneRepository,
    private val sceneController: SceneController,
    private val autoScenes: AutoSceneSwitcher,
    private val engine: StreamingEngine,
    private val stream: StreamControl,
    private val coordinator: StreamStartCoordinator,
    private val media: AgentMedia,
    private val pomodoro: PomodoroWidgetManager,
    thumbnails: MediaMetadataReplayThumbnailStore,
) {
    private val replays = ReplayLibrary(replayStorage(context), thumbnails)

    fun status(): JsonObject = buildJsonObject {
        put("stream", stream.status.value.name)
        put("source", engine.activeSourceKind.value.name)
        put("recording", engine.replayState.value is ReplayState.Recording)
        put(
            "targets",
            JsonArray(
                engine.targetStates.value.mapIndexed { index, target ->
                    buildJsonObject {
                        put("index", index)
                        put("status", target.status.name)
                        put("bitrateKbps", target.bitrateKbps?.let(::JsonPrimitive) ?: JsonNull)
                    }
                },
            ),
        )
    }

    suspend fun preflight(): JsonObject = withContext(Dispatchers.Main.immediate) {
        coordinator.checkSettings()
        buildJsonObject {
            put("foreground", AgentForeground.allowed())
            put("permissions", JsonArray(requiredPermissions().map(::JsonPrimitive)))
            put("screenCaptureConsentRequired", engine.needsScreenCaptureConsent())
            put(
                "issues",
                JsonArray(
                    coordinator.configIssues.value.map {
                        buildJsonObject {
                            put("severity", it.severity.name)
                            put("key", context.resources.getResourceEntryName(it.messageRes))
                        }
                    },
                ),
            )
        }
    }

    suspend fun start(): JsonObject = withContext(Dispatchers.Main.immediate) {
        checkCapture()
        if (!coordinator.start()) throw AgentFailure("STREAM_START_REJECTED")
        accepted()
    }

    suspend fun stop(): JsonObject = withContext(Dispatchers.Main.immediate) {
        stream.stop()
        accepted()
    }

    suspend fun preview(): JsonObject = withContext(Dispatchers.Main.immediate) {
        checkCapture(audio = false)
        val frame = engine.composedPreview() ?: throw AgentFailure("PREVIEW_UNAVAILABLE")
        try {
            checkCapture(audio = false)
            withContext(Dispatchers.Default) { encodePreview(frame) }.also { checkCapture(audio = false) }
        } finally {
            frame.recycle()
        }
    }

    private fun encodePreview(frame: Bitmap): JsonObject {
        val scale = minOf(1.0, 480.0 / maxOf(frame.width, frame.height))
        val width = (frame.width * scale).roundToInt().coerceAtLeast(1)
        val height = (frame.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = frame.scale(width, height)
        try {
            val bytes = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, 80, bytes) || bytes.size() > 128 * 1024) {
                throw AgentFailure("PREVIEW_ENCODING_FAILED")
            }
            return buildJsonObject {
                put("mimeType", "image/jpeg")
                put("width", width)
                put("height", height)
                put("base64", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
            }
        } finally {
            if (scaled !== frame) scaled.recycle()
        }
    }

    suspend fun cameraState(): JsonObject = withContext(Dispatchers.Main.immediate) {
        engine.refreshUvcVideoDevices()
        buildJsonObject {
            put("zoom", engine.currentCameraZoom()?.let(::JsonPrimitive) ?: JsonNull)
            put(
                "zoomRange",
                engine.cameraZoomRange()?.let { range ->
                    buildJsonObject {
                        put("min", range.min)
                        put("max", range.max)
                    }
                } ?: JsonNull,
            )
            put("torch", engine.torchEnabled.value)
            put("autoExposure", engine.autoExposureEnabled.value)
            put("autoWhiteBalance", engine.autoWhiteBalanceEnabled.value)
            put("exposure", engine.exposure.value)
            put(
                "exposureRange",
                engine.exposureRange.value?.let { range ->
                    buildJsonObject {
                        put("min", range.first)
                        put("max", range.last)
                    }
                } ?: JsonNull,
            )
            put("focusMode", engine.focusMode.value.name)
            put("filter", engine.activeFilter.value.name)
            put("lowLightBoost", engine.lowLightBoostEnabled.value)
            put("filters", JsonArray(VideoFilter.entries.map { JsonPrimitive(it.name) }))
            put("lutPresets", JsonArray(LutPreset.entries.map { JsonPrimitive(it.name) }))
            put("colorSpaces", JsonArray(ColorSpace.entries.map { JsonPrimitive(it.name) }))
            put("whiteBalanceAvailable", engine.hasWhiteBalanceControl())
            put("stabilizationModes", JsonArray(engine.supportedStabilizationModes().map { JsonPrimitive(it.name) }))
            put(
                "lenses",
                JsonArray(
                    engine.getAvailableLenses().map { lens ->
                        buildJsonObject {
                            put("id", lens.id)
                            put("type", lens.type.name)
                            put("active", lens.isActive)
                        }
                    },
                ),
            )
            put(
                "uvcDevices",
                JsonArray(
                    engine.uvcVideoDevices.value.map { device ->
                        buildJsonObject {
                            put("id", device.deviceName)
                            put("permissionGranted", device.permissionGranted)
                            put("locator", device.locator)
                        }
                    },
                ),
            )
        }
    }

    suspend fun camera(action: String, params: AgentParameters): JsonObject = withContext(Dispatchers.Main.immediate) {
        val applied = when (action) {
            "zoom" -> {
                val value = params.float(VALUE)
                val domain = engine.cameraZoomRange() ?: unavailable()
                require(value in domain.min..domain.max)
                engine.applyZoomPreset(engine.isFrontCamera(), value)
            }
            "torch" -> engine.setTorchEnabled(params.boolean(ENABLED))
            "focus" -> engine.setCameraFocusDistance(params.float("diopters").also { require(it >= 0f) })
            "focusMode" -> engine.setFocusMode(enumValueOf<FocusMode>(params.string(VALUE)))
            "focusAt" -> engine.focusAt(params.float("x"), params.float("y"))
            "lowLight" -> engine.setLowLightBoost(params.boolean(ENABLED))
            "lens" -> engine.selectLens(params.string("id"))
            "exposure" -> engine.setExposure(params.int(VALUE).also { require(it in (engine.exposureRange.value ?: unavailable())) })
            "autoExposure" -> engine.setAutoExposure(params.boolean(ENABLED))
            "autoWhiteBalance" -> engine.setAutoWhiteBalance(params.boolean(ENABLED))
            "filter" -> engine.setVideoFilter(enumValueOf<VideoFilter>(params.string(VALUE)))
            "lut" -> engine.setLutPreset(enumValueOf<LutPreset>(params.string(VALUE)))
            "colorSpace" -> engine.setColorSpace(enumValueOf<ColorSpace>(params.string(VALUE)))
            else -> false
        }
        if (!applied) unavailable()
        cameraState()
    }

    suspend fun source(params: AgentParameters): JsonObject {
        val source = enumValueOf<VideoSourceKind>(params.string("kind"))
        val asset = if (source == VideoSourceKind.VIDEO_PLAYER) {
            media.resolve(params.string("assetId"), video = true).toUri()
        } else {
            null
        }
        val replay = if (source == VideoSourceKind.REPLAY) replayFile(params.string("id")) else null
        return withContext(Dispatchers.Main.immediate) {
            val applied = when (source) {
                VideoSourceKind.UVC -> selectUvcSource(params)
                VideoSourceKind.VIDEO_PLAYER -> asset != null && engine.setVideoPlayerUri(asset) && engine.switchSource(source)
                VideoSourceKind.REPLAY -> replay != null && engine.useReplayAsSource(replay)
                else -> engine.switchSource(source)
            }
            if (!applied) unavailable()
            if (source == VideoSourceKind.SCREEN_CAPTURE && engine.needsScreenCaptureConsent()) {
                throw AgentFailure(USER_ACTION_REQUIRED)
            }
            status()
        }
    }

    private fun selectUvcSource(params: AgentParameters): Boolean {
        engine.refreshUvcVideoDevices()
        val id = params.optionalString("id")
        val device = engine.uvcVideoDevices.value.firstOrNull { id == null || it.deviceName == id }
            ?: unavailable()
        if (!device.permissionGranted) throw AgentFailure(USER_ACTION_REQUIRED)
        return engine.selectUvcDevice(device.deviceName)
    }

    suspend fun activate(id: String): JsonObject {
        val scene = scenes.scenesFlow.first().find { it.id == id } ?: notFound()
        if (!scene.enabled) unavailable()
        withContext(Dispatchers.Main.immediate) { sceneController.applyScene(scene) }
        if (scenes.activeSceneIdFlow.first() != id) unavailable()
        return buildJsonObject {
            put("activeId", id)
            put("userActionRequired", scene.videoSource == SceneVideoSource.SCREEN_CAPTURE || engine.needsScreenCaptureConsent())
        }
    }

    suspend fun autoSwitch(params: AgentParameters): JsonObject = withContext(Dispatchers.Main.immediate) {
        val seconds = params.long("intervalSeconds")
        require(seconds in AutoSceneSwitcher.MIN_INTERVAL_SECONDS..86_400)
        autoScenes.setIntervalSeconds(seconds)
        autoScenes.setEnabled(params.boolean(ENABLED))
        buildJsonObject {
            put(ENABLED, autoScenes.enabled.value)
            put("intervalSeconds", autoScenes.intervalSeconds.value)
        }
    }

    suspend fun replaySetting(enabled: Boolean): JsonObject = withContext(Dispatchers.Main.immediate) {
        val recording = engine.replayState.value is ReplayState.Recording
        if (enabled && !recording) {
            val settings = repository.appSettingsFlow.first()
            checkCapture(settings.replayAudioMode == ReplayAudioMode.ALL)
            if (!engine.startConfiguredReplay(settings)) unavailable()
        } else if (!enabled && recording) {
            engine.stopReplay()
        }
        status()
    }

    suspend fun replays(): JsonArray = withContext(Dispatchers.IO) {
        JsonArray(
            replays.items().map {
                buildJsonObject {
                    put("id", it.name)
                    put("bytes", it.length())
                    put("modifiedMillis", it.lastModified())
                }
            },
        )
    }

    suspend fun deleteReplay(id: String): JsonObject = withContext(Dispatchers.IO) {
        val file = replayFile(id)
        if ((engine.replayState.value as? ReplayState.Recording)?.file == file) throw AgentFailure("BUSY")
        if (!replays.delete(file)) throw AgentFailure("DELETE_FAILED")
        accepted()
    }

    suspend fun pomodoro(action: String, id: String): JsonObject {
        val widget = scenes.widgetsFlow.first().find { it.id == id && it.type == WidgetType.POMODORO } ?: notFound()
        return withContext(Dispatchers.Main.immediate) {
            when (action) {
                "start" -> pomodoro.start(widget)
                "pause" -> pomodoro.pause(id)
                "skip" -> pomodoro.skip(id)
                "reset" -> pomodoro.reset(id)
            }
            val state = pomodoro.states.value[id] ?: unavailable()
            buildJsonObject {
                put("running", state.running)
                put("phase", state.phase.name)
                put("remainingSeconds", state.remainingSeconds)
                put("completedWorkSessions", state.completedWorkSessions)
            }
        }
    }

    private fun checkCapture(audio: Boolean = true) {
        if (!AgentForeground.allowed()) throw AgentFailure("APP_NOT_FOREGROUND")
        if (requiredPermissions(audio).isNotEmpty() || engine.needsScreenCaptureConsent()) {
            throw AgentFailure(USER_ACTION_REQUIRED)
        }
    }

    private fun requiredPermissions(audio: Boolean = true): List<String> = buildList {
        if (engine.sceneNeedsCameraPermission() && !granted(Manifest.permission.CAMERA)) add(Manifest.permission.CAMERA)
        if (audio && !granted(Manifest.permission.RECORD_AUDIO)) add(Manifest.permission.RECORD_AUDIO)
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun replayFile(id: String): File = withContext(Dispatchers.IO) {
        replays.items().find { it.name == id } ?: notFound()
    }

    companion object {
        private const val USER_ACTION_REQUIRED = "USER_ACTION_REQUIRED"
        private const val ENABLED = "enabled"
        private const val VALUE = "value"
        fun accepted(): JsonObject = buildJsonObject { put("accepted", true) }
        fun unavailable(): Nothing = throw AgentFailure("UNAVAILABLE_IN_CURRENT_STATE")
    }
}
