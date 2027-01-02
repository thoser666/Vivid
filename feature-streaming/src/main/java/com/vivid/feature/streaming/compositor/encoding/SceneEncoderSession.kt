package com.vivid.feature.streaming.compositor.encoding

import android.content.Context
import android.view.Surface
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.NoVideoSource
import com.pedro.encoder.utils.CodecUtil
import com.pedro.library.base.recording.RecordController
import com.pedro.library.multiple.MultiStream
import com.pedro.library.multiple.MultiType
import com.pedro.library.view.GlStreamInterface
import com.vivid.core.data.AudioBusMixState
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.ResolvedEncoderConfig
import com.vivid.core.data.VideoCodecPreference
import com.vivid.feature.streaming.KeyframeIntervalController
import com.vivid.feature.streaming.compositor.SceneRenderClock
import com.vivid.feature.streaming.compositor.audio.SceneAudioInput
import com.vivid.feature.streaming.compositor.audio.SceneAudioInputKind
import com.vivid.feature.streaming.compositor.audio.SceneAudioRouterSource
import java.io.Closeable
import java.io.File

/** Which encoder preparation step returned false. */
internal enum class MediaPreparationFailure { AUDIO, VIDEO, AUDIO_AND_VIDEO }

/**
 * One compositor output encoder shared by all RTMP targets and the MP4 muxer.
 * Owns no camera; sources render into [gl]. Calls must be serialized by the owner.
 * StreamingEngine owns routing and borrows source controls from the capture backend.
 */
class SceneEncoderSession internal constructor(
    private val stream: MultiStream,
    private val targetCount: Int,
    private val audio: SceneAudioRouterSource = SceneAudioRouterSource(),
) : Closeable {
    init { require(targetCount > 0) }
    internal var beforeGlStop: () -> Unit = {}
    internal var frameClock: SceneRenderClock = SceneRenderClock()
    val gl: GlStreamInterface get() = stream.getGlInterface()
    private var preparedFps = 0
    private val targets = mutableSetOf<Int>()
    private var recordingAudio: Boolean? = null
    private var requestedAudio = SceneAudioInput(
        SceneAudioInputKind.MICROPHONE,
        SceneAudioInputKind.MICROPHONE,
        ::MicrophoneSource,
    )
    private var requestedMedia: SceneAudioInput? = null
    internal val audioInputKey: Any get() = audio.requestedKey
    private var prepared = false
    private var closed = false

    /** Result of the last [prepare] call; null after success or before the first call. */
    internal var lastPreparationFailure: MediaPreparationFailure? = null
        private set
    val isStreaming: Boolean get() = targets.isNotEmpty()
    val isRecording: Boolean get() = recordingAudio != null

    /** No second video encoder or recording resolution is requested. */
    fun prepare(
        config: ResolvedEncoderConfig,
        portrait: Boolean = false,
        bitrateKbps: Int? = null,
        keyframeIntervalSeconds: Int = KeyframeIntervalController.INTERVAL_SECONDS,
    ): Boolean {
        check(!closed && !isStreaming && !isRecording && !gl.isRunning)
        audio.select(SceneAudioRouterSource.disabled())
        prepared = false
        lastPreparationFailure = null
        val codec = when (config.codec) {
            VideoCodecPreference.H265 -> VideoCodec.H265
            VideoCodecPreference.AV1 -> VideoCodec.AV1
            else -> VideoCodec.H264
        }
        stream.forceCodecType(CodecUtil.CodecType.HARDWARE, CodecUtil.CodecType.FIRST_COMPATIBLE_FOUND)
        stream.setVideoCodec(codec)
        val preset = config.preset
        // Keep RootEncoder's internal force-render loop off: its callback submits
        // to the GL executor without a shutdown guard (RootEncoder #2233). Our
        // app-owned clock catches RejectedExecutionException on this stack.
        preparedFps = config.fps
        frameClock.update(gl, config.fps, retireWhenStopped = false)
        val videoPrepared = stream.prepareVideo(
            if (portrait) preset.height else preset.width,
            if (portrait) preset.width else preset.height,
            (bitrateKbps ?: preset.videoBitrateKbps) * 1_000,
            config.fps,
            keyframeIntervalSeconds,
            0,
        )
        val audioPrepared = if (videoPrepared) stream.prepareAudio(32_000, true, 64_000) else false
        prepared = videoPrepared && audioPrepared
        lastPreparationFailure = when {
            prepared -> null
            !videoPrepared -> MediaPreparationFailure.VIDEO
            else -> MediaPreparationFailure.AUDIO
        }
        if (!prepared) frameClock.update(null)
        return prepared
    }

    fun startTarget(index: Int, url: String) {
        checkReady()
        require(index in 0 until targetCount && url.isNotBlank())
        check(index !in targets)
        targets.add(index)
        try {
            frameClock.update(gl, preparedFps, retireWhenStopped = false)
            syncAudio()
            stream.startStream(MultiType.RTMP, index, url)
        } catch (failure: Exception) {
            targets.remove(index)
            runCatching { stream.stopStream(MultiType.RTMP, index) }
            if (!isStreaming) {
                runCatching {
                    if (!isRecording && !stream.isOnPreview) {
                        beforeGlStop()
                        frameClock.update(null)
                    }
                    prepared = stream.stopStream()
                }
            }
            runCatching { syncAudio() }
            throw failure
        }
    }

    fun stopTarget(index: Int) {
        if (!targets.remove(index)) return
        // Release the microphone before RootEncoder re-prepares stopped encoders.
        try { syncAudio() } finally {
            try { stream.stopStream(MultiType.RTMP, index) } finally {
                // The indexed overload checks clients before disconnecting them.
                // Finish the shared encoder explicitly after the last disconnect.
                if (!isStreaming) {
                    if (!isRecording && !stream.isOnPreview) {
                        beforeGlStop()
                        frameClock.update(null)
                    }
                    prepared = stream.stopStream()
                }
            }
        }
    }

    fun startRecording(
        file: File,
        includeAudio: Boolean,
        listener: RecordController.Listener = RecordController.Listener { },
    ): Boolean {
        checkReady()
        check(!isRecording)
        file.parentFile?.mkdirs()
        recordingAudio = includeAudio
        return try {
            frameClock.update(gl, preparedFps, retireWhenStopped = false)
            syncAudio()
            // StreamBase defaults NoVideoSource to AUDIO. Composited video must
            // always be explicitly selected, including for video-only recording.
            val tracks = if (includeAudio) {
                RecordController.RecordTracks.ALL
            } else {
                RecordController.RecordTracks.VIDEO
            }
            stream.startRecord(file.absolutePath, tracks, listener)
            true
        } catch (_: Exception) {
            recordingAudio = null
            runCatching { stream.stopRecord() }
            if (!isStreaming && !stream.isOnPreview) frameClock.update(null)
            runCatching { syncAudio() }
            false
        }
    }

    fun stopRecording() {
        if (!isRecording) return
        recordingAudio = null
        try { syncAudio() } finally {
            if (!isStreaming && !stream.isOnPreview) {
                beforeGlStop()
                frameClock.update(null)
            }
            prepared = stream.stopRecord()
        }
    }

    /** Idle preview starts GL/NoVideoSource without allocating hardware encoders. */
    fun startPreview(surface: Surface, width: Int, height: Int) {
        check(!closed)
        stopPreview()
        stream.startPreview(surface, width, height)
        frameClock.update(gl, 30, retireWhenStopped = false)
    }

    fun stopPreview() {
        if (stream.isOnPreview) {
            if (!isStreaming && !isRecording) {
                beforeGlStop()
                frameClock.update(null)
            }
            stream.stopPreview()
        }
    }

    fun setFpsListener(listener: (Int) -> Unit) { stream.setFpsListener { listener(it) } }

    fun setRecordController(controller: RecordController) { stream.setRecordController(controller) }

    fun setBitrateKbps(kbps: Int) {
        require(kbps > 0 && kbps <= Int.MAX_VALUE / 1_000)
        checkReady()
        stream.setVideoBitrateOnFly(kbps * 1_000)
    }

    private fun checkReady() { check(prepared && !closed) { "Scene encoder is not prepared" } }

    /**
     * Changes only the input of the existing audio encoder, including during
     * recording. Scene file/video audio feeds the MEDIA bus while the
     * microphone stays on the MICROPHONE bus; null returns to microphone only.
     */
    internal fun setAudioInput(input: SceneAudioInput?, force: Boolean = false) {
        check(!closed)
        if (input != null && input.kind == SceneAudioInputKind.MEDIA_FILE) {
            requestedMedia = input
            if (isStreaming || recordingAudio == true) audio.selectMedia(input, force)
            return
        }
        val next = input ?: SceneAudioInput(
            SceneAudioInputKind.MICROPHONE,
            SceneAudioInputKind.MICROPHONE,
            ::MicrophoneSource,
        )
        requestedAudio = next
        requestedMedia = null
        if (isStreaming || recordingAudio == true) {
            audio.select(next, force)
            audio.selectMedia(null, force)
        }
    }

    internal fun seekFileAudio(positionSeconds: Double) = audio.seekFileAudio(positionSeconds)

    internal fun configureAudioChain(document: AudioChainDocument) = audio.configureAudioChain(document)

    internal fun setMicAudioStateListener(listener: ((MicAudioState) -> Unit)?) =
        audio.setAudioStateListener(listener)

    internal fun setBusStateListener(listener: ((AudioBusMixState) -> Unit)?) =
        audio.setBusStateListener(listener)

    /** Mixes app cue PCM into the CUES bus; no-op while no audio route runs. */
    internal fun pushCue(samples: ShortArray, frames: Int, timestampUs: Long) =
        audio.pushCue(samples, frames, timestampUs)

    private fun syncAudio() {
        val active = isStreaming || recordingAudio == true
        audio.select(if (active) requestedAudio else SceneAudioRouterSource.disabled())
        audio.selectMedia(if (active) requestedMedia else null)
    }

    override fun close() {
        if (closed) return
        try {
            targets.toList().forEach { index -> runCatching { stopTarget(index) } }
            runCatching { stopRecording() }
        } finally {
            closed = true
            prepared = false
            frameClock.update(null)
            beforeGlStop()
            try { stream.release() } finally {
                try { audio.release() } finally {
                    try { gl.deAttachPreview() } finally { if (gl.isRunning) gl.stop() }
                }
            }
        }
    }

    companion object {
        /** The silent source avoids opening a microphone for video-only recording. */
        fun create(context: Context, checkers: List<ConnectChecker>): SceneEncoderSession {
            require(checkers.isNotEmpty())
            val audio = SceneAudioRouterSource()
            return SceneEncoderSession(
                MultiStream(
                    context,
                    checkers.toTypedArray(),
                    emptyArray(),
                    emptyArray(),
                    emptyArray(),
                    NoVideoSource(),
                    audio,
                ),
                checkers.size,
                audio,
            )
        }
    }
}
