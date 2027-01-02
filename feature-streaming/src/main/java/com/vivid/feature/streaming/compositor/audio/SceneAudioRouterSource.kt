package com.vivid.feature.streaming.compositor.audio

import com.pedro.encoder.Frame
import com.pedro.encoder.input.audio.GetMicrophoneData
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.audio.NoAudioSource
import com.pedro.encoder.input.sources.audio.SilenceAudioSource
import com.vivid.core.data.AudioBus
import com.vivid.core.data.AudioBusMixState
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import timber.log.Timber

internal enum class SceneAudioInputKind { DISABLED, MICROPHONE, MEDIA_FILE, CUE }

internal data class SceneAudioInput(
    val key: Any,
    val kind: SceneAudioInputKind = defaultKind(key),
    val create: () -> AudioSource,
) {
    companion object {
        private fun defaultKind(key: Any): SceneAudioInputKind = when (key) {
            SceneAudioInputKind.MICROPHONE -> SceneAudioInputKind.MICROPHONE
            SceneAudioInputKind.MEDIA_FILE -> SceneAudioInputKind.MEDIA_FILE
            SceneAudioInputKind.CUE -> SceneAudioInputKind.CUE
            SceneAudioInputKind.DISABLED -> SceneAudioInputKind.DISABLED
            else -> SceneAudioInputKind.MEDIA_FILE
        }
    }
}

/**
 * A stable RootEncoder input keeps the prepared audio format and encoder across
 * live source changes. Control calls serialize separately from PCM delivery:
 * stopping a decoder never waits for its callback while holding the callback lock.
 *
 * PCM runs through [AudioBusMixer] (#649): the microphone route feeds the
 * MICROPHONE bus, scene file/video audio feeds the MEDIA bus, and app cues feed
 * the CUES bus. Microphone and media may run at the same time; switching a
 * source clears only its bus. The legacy primary `select(file)` route stays
 * exclusive for existing callers.
 */
internal class SceneAudioRouterSource(
    private val timeSourceMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val fallback: () -> AudioSource = ::SilenceAudioSource,
) : AudioSource() {
    private val control = Any()
    private val delivery = Any()
    private data class Profile(val rate: Int, val stereo: Boolean, val echo: Boolean, val noise: Boolean)
    private var profile: Profile? = null

    @Volatile private var desired = disabled()
    private var delegate: AudioSource? = null
    private var generation = 0L
    private var running = false

    @Volatile private var mediaInput: SceneAudioInput? = null
    private var mediaDelegate: AudioSource? = null
    private var mediaGeneration = 0L
    private var cueBound = false

    @Volatile private var closed = false
    private var recoveryNeeded = false

    private val mixer = AudioBusMixer()
    private var shortScratch = ShortArray(0)
    private val mixFrame = Frame(ByteArray(0), 0, 0, 0L)
    private var audioConfig = AudioChainDocument()
    private var audioStateListener: ((MicAudioState) -> Unit)? = null
    private var lastEmittedState: MicAudioState? = null
    private var lastEmitAtMs = Long.MIN_VALUE
    private var busStateListener: ((AudioBusMixState) -> Unit)? = null
    private var lastEmittedBusState: AudioBusMixState? = null
    private var lastBusEmitAtMs = Long.MIN_VALUE

    val requestedKey: Any get() = synchronized(control) { desired.key }
    val requestedMediaKey: Any? get() = synchronized(control) { mediaInput?.key }

    override fun create(sampleRate: Int, isStereo: Boolean, echoCanceler: Boolean, noiseSuppressor: Boolean): Boolean {
        synchronized(control) {
            check(!closed && !isRunning())
            require(sampleRate > 0)
            profile = Profile(sampleRate, isStereo, echoCanceler, noiseSuppressor)
        }
        return true
    }

    /** Preparing a new primary input can fail without stopping the input currently on air. */
    fun select(input: SceneAudioInput, force: Boolean = false) {
        synchronized(control) {
            check(!closed)
            if (input.key == desired.key && !force && !recoveryNeeded) return
            if (input.kind == SceneAudioInputKind.MEDIA_FILE) {
                // An exclusive file route must not share the media bus with the media slot.
                clearMediaLocked()
            }
            if (!isRunning()) {
                desired = input
                recoveryNeeded = false
                return
            }
            val candidate = prepare(input.create) // The previous delegate is still running.
            val previous = desired
            val old = detach()
            try {
                old?.let(::dispose)
                activate(candidate, input)
                desired = input
                recoveryNeeded = false
            } catch (error: Throwable) {
                cleanup(detach() ?: candidate, error)
                recoverSwitch(previous, error)
                throw error
            }
        }
    }

    /**
     * Binds or clears the scene file/video audio slot on the MEDIA bus while the
     * primary route (normally the microphone) keeps running. Replacing or
     * clearing the media source touches only the media bus.
     */
    fun selectMedia(input: SceneAudioInput?, force: Boolean = false) {
        synchronized(control) {
            check(!closed)
            if (input?.key == mediaInput?.key && !force) return
            if (!isRunning()) {
                mediaInput = input
                return
            }
            if (input == null) {
                mediaInput = null
                val old = detachMedia()
                old?.let(::dispose)
                return
            }
            val candidate = try {
                prepare(input.create)
            } catch (error: Throwable) {
                val previous = mediaInput
                mediaInput = null
                val old = detachMedia()
                runCatching { old?.let(::dispose) }.onFailure { Timber.w(it, "Could not dispose scene media audio") }
                if (previous != null) {
                    runCatching {
                        activateMedia(prepare(previous.create))
                        mediaInput = previous
                    }
                }
                throw error
            }
            val previous = mediaInput
            val old = detachMedia()
            try {
                old?.let(::dispose)
                activateMedia(candidate)
                mediaInput = input
            } catch (error: Throwable) {
                cleanup(detachMedia() ?: candidate, error)
                if (previous != null) {
                    try {
                        activateMedia(prepare(previous.create))
                        mediaInput = previous
                    } catch (restore: Exception) {
                        error.addSuppressed(restore)
                        mediaInput = null
                    }
                } else {
                    mediaInput = null
                }
                throw error
            }
        }
    }

    private fun clearMediaLocked() {
        val old = detachMedia()
        mediaInput = null
        old?.let(::dispose)
    }

    override fun start(getMicrophoneData: GetMicrophoneData) {
        synchronized(control) {
            check(created && !closed)
            synchronized(delivery) {
                this.getMicrophoneData = getMicrophoneData
                if (running) return
                running = true
            }
            var candidate: AudioSource? = null
            try {
                candidate = prepare(desired.create)
                activate(candidate, desired)
                recoveryNeeded = false
            } catch (error: Throwable) {
                val failed = detach()
                (failed ?: candidate)?.let { cleanup(it, error) }
                synchronized(delivery) {
                    running = false
                    this.getMicrophoneData = null
                }
                throw error
            }
            val pendingMedia = mediaInput
            if (pendingMedia != null) {
                try {
                    val media = prepare(pendingMedia.create)
                    activateMedia(media)
                } catch (error: Exception) {
                    Timber.w(error, "Could not start scene media audio")
                    runCatching { detachMedia()?.let(::dispose) }
                }
            }
        }
    }

    private fun prepare(factory: () -> AudioSource): AudioSource {
        val config = requireNotNull(profile)
        val candidate = factory()
        try {
            check(candidate.init(config.rate, config.stereo, config.echo, config.noise)) { "Could not prepare scene audio input" }
            return candidate
        } catch (error: Throwable) {
            cleanup(candidate, error)
            throw error
        }
    }

    private fun activate(candidate: AudioSource, input: SceneAudioInput) {
        val token = synchronized(delivery) {
            when (input.kind) {
                SceneAudioInputKind.MICROPHONE ->
                    mixer.bind(AudioBus.MICROPHONE, mixer.input(AudioBus.MICROPHONE))
                SceneAudioInputKind.MEDIA_FILE -> {
                    mixer.bind(AudioBus.MICROPHONE, null)
                    mixer.bind(AudioBus.MEDIA, mixer.input(AudioBus.MEDIA))
                }
                else -> {
                    mixer.bind(AudioBus.MICROPHONE, null)
                    mixer.bind(AudioBus.MEDIA, null)
                }
            }
            delegate = candidate
            ++generation
        }
        candidate.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                deliver(frame, token, candidate, primary = true)
            }
        })
    }

    private fun activateMedia(candidate: AudioSource) {
        val token = synchronized(delivery) {
            mixer.bind(AudioBus.MEDIA, mixer.input(AudioBus.MEDIA))
            mediaDelegate = candidate
            ++mediaGeneration
        }
        candidate.start(object : GetMicrophoneData {
            override fun inputPCMData(frame: Frame) {
                deliver(frame, token, candidate, primary = false)
            }
        })
    }

    private fun deliver(frame: Frame, token: Long, candidate: AudioSource, primary: Boolean) {
        var emitted: MicAudioState? = null
        var emittedBus: AudioBusMixState? = null
        var listener: ((MicAudioState) -> Unit)? = null
        var busListener: ((AudioBusMixState) -> Unit)? = null
        synchronized(delivery) {
            val valid = if (primary) {
                running && generation == token && delegate === candidate && desired.kind != SceneAudioInputKind.DISABLED
            } else {
                running && mediaGeneration == token && mediaDelegate === candidate
            }
            if (!valid) return
            val bus = if (primary) {
                if (desired.kind == SceneAudioInputKind.MICROPHONE) AudioBus.MICROPHONE else AudioBus.MEDIA
            } else {
                AudioBus.MEDIA
            }
            val output = processFrameLocked(frame, bus)
            if (output != null) getMicrophoneData?.inputPCMData(output)
            val microphone = primary && desired.kind == SceneAudioInputKind.MICROPHONE
            val now = timeSourceMs()
            listener = audioStateListener
            if (listener != null) {
                val current = stateLocked(microphone)
                if (shouldEmitLocked(current, now)) {
                    lastEmittedState = current
                    lastEmitAtMs = now
                    emitted = current
                }
            }
            busListener = busStateListener
            if (busListener != null) {
                val currentBus = mixer.snapshot()
                if (shouldEmitBusLocked(currentBus, now)) {
                    lastEmittedBusState = currentBus
                    lastBusEmitAtMs = now
                    emittedBus = currentBus
                }
            }
        }
        emitted?.let { listener?.invoke(it) }
        emittedBus?.let { busListener?.invoke(it) }
    }

    /** Returns the frame to deliver to the encoder, or null while another bus drives the clock. */
    private fun processFrameLocked(frame: Frame, bus: AudioBus): Frame? {
        if (bus != AudioBus.MICROPHONE && (frame.size <= 0 || frame.size % PCM16_STEREO_BYTES != 0)) {
            // Opaque or non-stereo packets keep the legacy passthrough path.
            return when (mixer.clockSource()) {
                bus, null -> frame
                else -> null
            }
        }
        val frames = frame.size / PCM16_STEREO_BYTES
        if (frames <= 0) return null
        if (shortScratch.size < frames * 2) shortScratch = ShortArray(frames * 2)
        val offset = frame.offset
        val buffer = frame.buffer
        for (i in 0 until frames) {
            val base = offset + i * PCM16_STEREO_BYTES
            shortScratch[i * 2] = readPcm16(buffer, base).toShort()
            shortScratch[i * 2 + 1] = readPcm16(buffer, base + 2).toShort()
        }
        mixer.input(bus).push(shortScratch, frames, frame.timeStamp)
        if (mixer.clockSource() != bus) return null
        val rendered = mixer.render(mixFrame, frames)
        if (bus != AudioBus.MICROPHONE && rendered.size == frame.size && sameBytes(rendered, frame)) return frame
        return rendered
    }

    private fun sameBytes(rendered: Frame, frame: Frame): Boolean {
        val out = rendered.buffer
        val original = frame.buffer
        for (i in 0 until rendered.size) {
            if (out[i] != original[frame.offset + i]) return false
        }
        return true
    }

    private fun readPcm16(buffer: ByteArray, index: Int): Int {
        val low = buffer[index].toInt() and 0xFF
        val high = buffer[index + 1].toInt()
        return (high shl 8) or low
    }

    /**
     * Mixes app cue PCM into the CUES bus. A missing or failing cue is logged by
     * [AppCueSource] and never opens the microphone or another source.
     */
    fun pushCue(samples: ShortArray, frames: Int, timestampUs: Long) {
        synchronized(delivery) {
            if (closed || !running) return
            if (!cueBound) {
                mixer.bind(AudioBus.CUES, mixer.input(AudioBus.CUES))
                cueBound = true
            }
            mixer.input(AudioBus.CUES).push(samples, frames, timestampUs)
            if (mixer.clockSource() == AudioBus.CUES) {
                val rendered = mixer.render(mixFrame, frames)
                getMicrophoneData?.inputPCMData(rendered)
            }
        }
    }

    private fun stateLocked(microphone: Boolean): MicAudioState {
        if (!microphone) {
            return MicAudioState(
                muted = audioConfig.muted,
                levelDbfs = MicrophoneAudioProcessor.FLOOR_DB,
                peakHoldDbfs = MicrophoneAudioProcessor.FLOOR_DB,
                bypassReason = MicBypassReason.NON_MIC_INPUT,
            )
        }
        return mixer.micState()
    }

    private fun shouldEmitLocked(state: MicAudioState, now: Long): Boolean {
        val previous = lastEmittedState ?: return true
        val categoryChanged = previous.muted != state.muted ||
            previous.gateOpen != state.gateOpen ||
            previous.limiterActive != state.limiterActive ||
            previous.bypassReason != state.bypassReason
        return categoryChanged || now - lastEmitAtMs >= EMIT_INTERVAL_MS
    }

    private fun shouldEmitBusLocked(state: AudioBusMixState, now: Long): Boolean {
        val previous = lastEmittedBusState ?: return true
        val categoryChanged = AudioBus.entries.any { bus ->
            previous.meter(bus).limiterActive != state.meter(bus).limiterActive ||
                previous.meter(bus).underrunCount != state.meter(bus).underrunCount ||
                previous.meter(bus).overflowCount != state.meter(bus).overflowCount
        }
        return categoryChanged || now - lastBusEmitAtMs >= EMIT_INTERVAL_MS
    }

    /** Applies the persisted chain document; no-op after release. */
    fun configureAudioChain(document: AudioChainDocument) {
        var emitted: MicAudioState? = null
        var emittedBus: AudioBusMixState? = null
        var listener: ((MicAudioState) -> Unit)? = null
        var busListener: ((AudioBusMixState) -> Unit)? = null
        synchronized(delivery) {
            if (closed) return
            audioConfig = document.normalized()
            mixer.configure(audioConfig)
            val microphone = running && desired.kind == SceneAudioInputKind.MICROPHONE
            val now = timeSourceMs()
            listener = audioStateListener
            if (listener != null) {
                val current = stateLocked(microphone)
                lastEmittedState = current
                lastEmitAtMs = now
                emitted = current
            }
            busListener = busStateListener
            if (busListener != null) {
                val currentBus = mixer.snapshot()
                lastEmittedBusState = currentBus
                lastBusEmitAtMs = now
                emittedBus = currentBus
            }
        }
        emitted?.let { listener?.invoke(it) }
        emittedBus?.let { busListener?.invoke(it) }
    }

    fun setAudioStateListener(listener: ((MicAudioState) -> Unit)?) {
        var initial: MicAudioState? = null
        synchronized(delivery) {
            audioStateListener = listener
            if (listener == null) {
                lastEmittedState = null
                lastEmitAtMs = Long.MIN_VALUE
            } else {
                val microphone = running && desired.kind == SceneAudioInputKind.MICROPHONE
                initial = stateLocked(microphone)
                lastEmittedState = initial
                lastEmitAtMs = timeSourceMs()
            }
        }
        if (listener != null) initial?.let(listener)
    }

    fun setBusStateListener(listener: ((AudioBusMixState) -> Unit)?) {
        var initial: AudioBusMixState? = null
        synchronized(delivery) {
            busStateListener = listener
            if (listener == null) {
                lastEmittedBusState = null
                lastBusEmitAtMs = Long.MIN_VALUE
            } else {
                initial = mixer.snapshot()
                lastEmittedBusState = initial
                lastBusEmitAtMs = timeSourceMs()
            }
        }
        if (listener != null) initial?.let(listener)
    }

    private fun detach(): AudioSource? = synchronized(delivery) {
        generation++
        when (desired.kind) {
            SceneAudioInputKind.MICROPHONE -> mixer.bind(AudioBus.MICROPHONE, null)
            SceneAudioInputKind.MEDIA_FILE -> mixer.bind(AudioBus.MEDIA, null)
            else -> Unit
        }
        delegate.also { delegate = null }
    }

    private fun detachMedia(): AudioSource? = synchronized(delivery) {
        mediaGeneration++
        mixer.bind(AudioBus.MEDIA, null)
        mediaDelegate.also { mediaDelegate = null }
    }

    private fun recoverSwitch(previous: SceneAudioInput, error: Throwable) {
        if (error is Exception) {
            recover(previous, error)
        } else {
            synchronized(delivery) {
                running = false
                getMicrophoneData = null
            }
        }
    }

    private fun recover(previous: SceneAudioInput, error: Exception) {
        var candidate: AudioSource? = null
        try {
            candidate = prepare(previous.create)
            activate(candidate, previous)
            recoveryNeeded = false
        } catch (restore: Exception) {
            error.addSuppressed(restore)
            (detach() ?: candidate)?.let { cleanup(it, error) }
            candidate = null
            recoveryNeeded = true
            try {
                candidate = prepare(fallback)
                activate(candidate, previous)
            } catch (silent: Exception) {
                error.addSuppressed(silent)
                (detach() ?: candidate)?.let { cleanup(it, error) }
                synchronized(delivery) {
                    running = false
                    getMicrophoneData = null
                }
            }
        }
    }

    private fun cleanup(source: AudioSource, error: Throwable) {
        try { dispose(source) } catch (close: Throwable) { error.addSuppressed(close) }
    }

    private fun dispose(source: AudioSource) {
        var error: Throwable? = null
        try { source.stop() } catch (failure: Throwable) { error = failure }
        try { source.release() } catch (failure: Throwable) {
            if (error == null) error = failure else error.addSuppressed(failure)
        }
        error?.let { throw it }
    }

    fun seekFileAudio(positionSeconds: Double) {
        synchronized(control) {
            ((delegate as? SceneFileAudioSource) ?: (mediaDelegate as? SceneFileAudioSource))
                ?.seekTo(positionSeconds)
        }
    }

    override fun isRunning(): Boolean = synchronized(delivery) { running }

    override fun stop() {
        synchronized(control) {
            val (old, oldMedia) = synchronized(delivery) {
                running = false
                getMicrophoneData = null
                generation++
                mediaGeneration++
                mixer.bind(AudioBus.MICROPHONE, null)
                mixer.bind(AudioBus.MEDIA, null)
                if (cueBound) {
                    mixer.bind(AudioBus.CUES, null)
                    cueBound = false
                }
                delegate.also { delegate = null } to mediaDelegate.also { mediaDelegate = null }
            }
            try {
                old?.let(::dispose)
            } finally {
                oldMedia?.let(::dispose)
            }
        }
    }

    override fun release() {
        synchronized(control) {
            if (closed) return
            closed = true
            try { stop() } finally {
                created = false
                profile = null
                desired = disabled()
                mediaInput = null
            }
        }
    }

    companion object {
        private const val EMIT_INTERVAL_MS = 50L // 20 Hz UI updates
        private const val PCM16_STEREO_BYTES = 4

        fun disabled() = SceneAudioInput(SceneAudioInputKind.DISABLED, SceneAudioInputKind.DISABLED, ::NoAudioSource)
    }
}
