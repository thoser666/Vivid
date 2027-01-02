package com.vivid.feature.streaming.compositor.audio

import com.pedro.encoder.Frame
import com.vivid.core.data.AudioBus
import com.vivid.core.data.AudioBusMeter
import com.vivid.core.data.AudioBusMixState
import com.vivid.core.data.AudioBusStrip
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.LimiterSettings
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import timber.log.Timber
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Sink for one bus. Sources push PCM16 stereo samples; nothing here blocks. */
internal interface BusInput {
    /** PCM16 stereo, 32 kHz, packet-aligned; called from the source callback. */
    fun push(samples: ShortArray, frames: Int, timestampUs: Long)

    /** Source has no more audio: EOF, source removed, cue ended. */
    fun drained()
}


/**
 * Mixes the microphone, media and app-cue buses (#649):
 *
 * ```
 * microphone PCM -> chain (mute, gate, AGC, chain limiter, sync offset) -> [MICROPHONE strip]
 * media PCM      -> [MEDIA strip]
 * cue PCM        -> [CUES strip]
 * three strips   -> sum -> fixed safety limiter -> PCM16 stereo frame
 * ```
 *
 * Each bus has a fixed 40 ms FIFO (two 20 ms packets) and a 10 ms gain/mute
 * ramp. The active primary source drives [render]: microphone, else media,
 * else cues ([clockSource]). The caller serializes all calls. After warm-up
 * [render] allocates nothing for equal or smaller packets.
 */
internal class AudioBusMixer(
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
) {
    val packetFrames: Int = max(1, sampleRate / 50) // 20 ms
    private val capacityFrames: Int = max(1, sampleRate / 25) // 40 ms
    private val rampSamples: Int = max(1, sampleRate / 100) // 10 ms
    private val safetyCeiling = dbToLinear(SAFETY_CEILING_DB)
    private val safetyReleaseAlpha = 1f - releaseCoefficient(SAFETY_RELEASE_MS)

    private val channels: List<BusChannel> = AudioBus.entries.map { BusChannel(it) }
    private val processor = MicrophoneAudioProcessor(sampleRate)

    private var configured = false
    private var micFailure = false
    private var safetyGain = 1f
    private var lastTimestampUs = 0L
    private var maxFrames = 0
    private var busScratch = FloatArray(0)
    private var mixScratch = FloatArray(0)
    private var micBytes = ByteArray(0)
    private var outBuffer = ByteArray(0)
    private val micFrame = Frame(ByteArray(0), 0, 0, 0L)

    val currentDocument: AudioChainDocument get() = processor.currentDocument

    /** Applies bus strips, the microphone chain and the sync offset. */
    fun configure(document: AudioChainDocument) {
        val normalized = document.normalized()
        processor.configure(normalized)
        channels.forEach { channel ->
            channel.applyStrip(normalized.busMix.strip(channel.bus), immediate = !configured)
        }
        configured = true
    }

    /** Source sink for [bus]; push PCM into it from the bus source callback. */
    fun input(bus: AudioBus): BusInput = channels[bus.ordinal].input

    /** Identifies the bound source of a bus; null clears only that bus. */
    fun bind(bus: AudioBus, input: BusInput?) {
        val channel = channels[bus.ordinal]
        channel.bound = input != null
        channel.clear()
        channel.resetState()
        if (bus == AudioBus.MICROPHONE) {
            processor.resetForSource()
            micFailure = false
        }
    }

    /** Primary source that drives rendering; a 20 ms timer drives the CUES case. */
    fun clockSource(): AudioBus? = when {
        channels[AudioBus.MICROPHONE.ordinal].bound -> AudioBus.MICROPHONE
        channels[AudioBus.MEDIA.ordinal].bound -> AudioBus.MEDIA
        channels[AudioBus.CUES.ordinal].bound -> AudioBus.CUES
        else -> null
    }

    /** Pulls one encoded packet; missing bus frames are silence. */
    fun render(out: Frame, frames: Int): Frame {
        require(frames >= 0) { "Frame count must not be negative" }
        if (frames == 0) return writeEmpty(out)
        ensureScratch(frames)
        val sampleCount = frames * 2
        mixScratch.fill(0f, 0, sampleCount)
        val clock = clockSource()
        val nowUs = if (clock != null && channels[clock.ordinal].hasTimestamp) {
            channels[clock.ordinal].lastTimestampUs
        } else {
            lastTimestampUs + frames * 1_000_000L / sampleRate
        }
        for (channel in channels) {
            if (!channel.bound) continue
            val ok = try {
                processBus(channel, frames, nowUs)
                true
            } catch (error: Exception) {
                Timber.w(error, "Audio bus %s failed; sending silence", channel.bus.name)
                channel.resetState()
                if (channel.bus == AudioBus.MICROPHONE) micFailure = true
                java.util.Arrays.fill(busScratch, 0, sampleCount, 0f)
                false
            }
            if (ok) {
                for (i in 0 until sampleCount) mixScratch[i] += busScratch[i]
            }
        }
        return writeMixed(out, frames, nowUs)
    }

    /** Drops all buffered PCM and filter memory; counters restart. */
    fun reset() {
        channels.forEach { channel ->
            channel.clear()
            channel.resetState()
            channel.underrunCount = 0
            channel.overflowCount = 0
        }
        processor.resetForSource()
        micFailure = false
        safetyGain = 1f
        lastTimestampUs = 0L
    }

    /** Microphone diagnostics, including a processing failure on the microphone bus. */
    fun micState(): MicAudioState {
        val snapshot = processor.snapshot()
        return if (micFailure) {
            snapshot.copy(
                gateOpen = false,
                agcGainDb = 0f,
                limiterActive = false,
                bypassReason = MicBypassReason.PROCESSING_ERROR,
            )
        } else {
            snapshot
        }
    }

    fun snapshot(): AudioBusMixState = AudioBusMixState(
        microphone = channels[AudioBus.MICROPHONE.ordinal].meter(),
        media = channels[AudioBus.MEDIA.ordinal].meter(),
        cues = channels[AudioBus.CUES.ordinal].meter(),
    )

    private fun processBus(channel: BusChannel, frames: Int, timestampUs: Long) {
        val sampleCount = frames * 2
        if (channel.bus == AudioBus.MICROPHONE) {
            processMicrophoneBus(channel, frames, timestampUs, sampleCount)
            return
        }
        val available = min(channel.sizeFrames, frames)
        if (available < frames) channel.underrunCount++
        var peak = 0f
        for (frame in 0 until frames) {
            val index = frame * 2
            val left: Float
            val right: Float
            if (frame < available) {
                val base = ((channel.readFrame + frame) % capacityFrames) * 2
                left = channel.samples[base] / PCM_FULL_SCALE
                right = channel.samples[base + 1] / PCM_FULL_SCALE
            } else {
                left = 0f
                right = 0f
            }
            val outPeak = processStrip(channel, left, right, index)
            if (outPeak > peak) peak = outPeak
        }
        channel.consume(available)
        finishLevel(channel, peak, frames)
    }

    private fun processMicrophoneBus(channel: BusChannel, frames: Int, timestampUs: Long, sampleCount: Int) {
        val byteCount = frames * PCM16_STEREO_BYTES
        if (micBytes.size < byteCount) micBytes = ByteArray(byteCount)
        val available = min(channel.sizeFrames, frames)
        if (available < frames) channel.underrunCount++
        for (frame in 0 until frames) {
            val base = frame * PCM16_STEREO_BYTES
            if (frame < available) {
                val src = ((channel.readFrame + frame) % capacityFrames) * 2
                writePcm16(micBytes, base, channel.samples[src].toInt())
                writePcm16(micBytes, base + 2, channel.samples[src + 1].toInt())
            } else {
                writePcm16(micBytes, base, 0)
                writePcm16(micBytes, base + 2, 0)
            }
        }
        channel.consume(available)
        micFrame.buffer = micBytes
        micFrame.offset = 0
        micFrame.size = byteCount
        micFrame.timeStamp = timestampUs
        val processed = processor.process(micFrame)
        val source = processed.buffer
        val offset = processed.offset
        val size = processed.size
        val usableFrames = (size / PCM16_STEREO_BYTES).coerceAtMost(frames)
        var peak = 0f
        for (frame in 0 until frames) {
            val index = frame * 2
            val left: Float
            val right: Float
            if (frame < usableFrames) {
                val base = offset + frame * PCM16_STEREO_BYTES
                left = readPcm16(source, base) / PCM_FULL_SCALE
                right = readPcm16(source, base + 2) / PCM_FULL_SCALE
            } else {
                left = 0f
                right = 0f
            }
            val outPeak = processStrip(channel, left, right, index)
            if (outPeak > peak) peak = outPeak
        }
        finishLevel(channel, peak, frames)
    }

    /** Applies the 10 ms gain/mute ramp and the bus limiter to one stereo frame. */
    private fun processStrip(channel: BusChannel, leftIn: Float, rightIn: Float, index: Int): Float {
        advanceRamp(channel)
        val gain = channel.gain * channel.muteGain
        var left = leftIn * gain
        var right = rightIn * gain
        if (channel.limiterEnabled) {
            val peak = max(abs(left), abs(right))
            val desired = if (peak > channel.ceilingLinear && peak > 0f) channel.ceilingLinear / peak else 1f
            if (desired < channel.limiterGain) {
                channel.limiterGain = desired
            } else {
                channel.limiterGain += (desired - channel.limiterGain) * channel.limiterReleaseAlpha
                if (channel.limiterGain > 1f) channel.limiterGain = 1f
            }
            channel.limiterActive = channel.limiterGain < 0.995f || desired < 1f
            left *= channel.limiterGain
            right *= channel.limiterGain
        } else {
            channel.limiterGain = 1f
            channel.limiterActive = false
        }
        busScratch[index] = left
        busScratch[index + 1] = right
        return max(abs(left), abs(right))
    }

    private fun advanceRamp(channel: BusChannel) {
        if (channel.gain != channel.gainTarget) {
            channel.gain += channel.gainStep
            if ((channel.gainStep > 0f && channel.gain >= channel.gainTarget) ||
                (channel.gainStep < 0f && channel.gain <= channel.gainTarget) ||
                channel.gainStep == 0f
            ) {
                channel.gain = channel.gainTarget
            }
        }
        if (channel.muteGain != channel.muteTarget) {
            channel.muteGain += channel.muteStep
            if ((channel.muteStep > 0f && channel.muteGain >= channel.muteTarget) ||
                (channel.muteStep < 0f && channel.muteGain <= channel.muteTarget) ||
                channel.muteStep == 0f
            ) {
                channel.muteGain = channel.muteTarget
            }
        }
    }

    private fun finishLevel(channel: BusChannel, peak: Float, frames: Int) {
        val level = linearToDb(peak)
        val packetMs = frames * 1_000f / sampleRate
        channel.levelDb = level
        channel.peakHoldDb = max(level, channel.peakHoldDb - PEAK_HOLD_DECAY_DB_PER_SECOND * packetMs / 1_000f)
            .coerceIn(FLOOR_DB, 0f)
    }

    private fun writeMixed(out: Frame, frames: Int, timestampUs: Long): Frame {
        val sampleCount = frames * 2
        val byteCount = frames * PCM16_STEREO_BYTES
        if (outBuffer.size < byteCount) outBuffer = ByteArray(byteCount)
        val maxPcm = floor(safetyCeiling * PCM_MAX).toInt().coerceIn(1, PCM_MAX)
        for (frame in 0 until frames) {
            val index = frame * 2
            var left = mixScratch[index]
            var right = mixScratch[index + 1]
            val peak = max(abs(left), abs(right))
            val desired = if (peak > safetyCeiling && peak > 0f) safetyCeiling / peak else 1f
            if (desired < safetyGain) {
                safetyGain = desired
            } else {
                safetyGain += (desired - safetyGain) * safetyReleaseAlpha
                if (safetyGain > 1f) safetyGain = 1f
            }
            left *= safetyGain
            right *= safetyGain
            val base = frame * PCM16_STEREO_BYTES
            writePcm16(outBuffer, base, quantize(left, maxPcm))
            writePcm16(outBuffer, base + 2, quantize(right, maxPcm))
        }
        out.buffer = outBuffer
        out.offset = 0
        out.size = byteCount
        out.timeStamp = timestampUs
        lastTimestampUs = timestampUs
        return out
    }

    private fun writeEmpty(out: Frame): Frame {
        out.buffer = ByteArray(0)
        out.offset = 0
        out.size = 0
        out.timeStamp = lastTimestampUs
        return out
    }

    private fun ensureScratch(frames: Int) {
        if (frames <= maxFrames) return
        maxFrames = frames
        busScratch = FloatArray(frames * 2)
        mixScratch = FloatArray(frames * 2)
    }

    private fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

    private fun linearToDb(linear: Float): Float =
        if (linear <= 1e-6f) FLOOR_DB else (20f * log10(linear)).coerceIn(FLOOR_DB, 0f)

    private fun releaseCoefficient(milliseconds: Float): Float {
        val samples = milliseconds.coerceAtLeast(0.1f) * sampleRate / 1_000f
        return exp(-1.0 / samples).toFloat()
    }

    private fun quantize(value: Float, maxPcm: Int): Int {
        if (!value.isFinite()) return 0
        return (value * PCM_MAX.toFloat()).roundToInt().coerceIn(-maxPcm, maxPcm)
    }

    private fun readPcm16(buffer: ByteArray, index: Int): Int {
        val low = buffer[index].toInt() and 0xFF
        val high = buffer[index + 1].toInt()
        return (high shl 8) or low
    }

    private fun writePcm16(buffer: ByteArray, index: Int, value: Int) {
        buffer[index] = (value and 0xFF).toByte()
        buffer[index + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private inner class BusChannel(val bus: AudioBus) {
        val samples = ShortArray(capacityFrames * 2)
        var readFrame = 0
        var sizeFrames = 0
        var lastTimestampUs = 0L
        var hasTimestamp = false
        var bound = false

        var gain = 1f
        var gainTarget = 1f
        var gainStep = 0f
        var muteGain = 1f
        var muteTarget = 1f
        var muteStep = 0f
        var limiterGain = 1f
        var limiterActive = false
        var limiterEnabled = true
        var ceilingLinear = 1f
        var limiterReleaseAlpha = 1f

        var levelDb = FLOOR_DB
        var peakHoldDb = FLOOR_DB
        var underrunCount = 0L
        var overflowCount = 0L

        val input = object : BusInput {
            override fun push(samples: ShortArray, frames: Int, timestampUs: Long) {
                if (frames <= 0 || samples.size < frames * 2) return
                var copyFrames = frames
                var startFrame = 0
                if (copyFrames > capacityFrames) {
                    startFrame = copyFrames - capacityFrames
                    copyFrames = capacityFrames
                    overflowCount++
                }
                val overflowFrames = sizeFrames + copyFrames - capacityFrames
                if (overflowFrames > 0) {
                    consume(min(overflowFrames, sizeFrames))
                    overflowCount++
                }
                for (i in 0 until copyFrames) {
                    val dst = ((readFrame + sizeFrames) % capacityFrames) * 2
                    val src = (startFrame + i) * 2
                    this@BusChannel.samples[dst] = samples[src]
                    this@BusChannel.samples[dst + 1] = samples[src + 1]
                    sizeFrames++
                }
                lastTimestampUs = timestampUs
                hasTimestamp = true
            }

            override fun drained() {
                clear()
            }
        }

        fun clear() {
            readFrame = 0
            sizeFrames = 0
        }

        fun consume(frames: Int) {
            if (frames <= 0) return
            val consumed = min(frames, sizeFrames)
            readFrame = (readFrame + consumed) % capacityFrames
            sizeFrames -= consumed
        }

        fun applyStrip(strip: AudioBusStrip, immediate: Boolean) {
            val normalized = strip.normalized()
            val target = dbToLinear(normalized.gainDb)
            val nextMuteTarget = if (normalized.muted) 0f else 1f
            if (immediate) {
                gain = target
                gainTarget = target
                gainStep = 0f
                muteGain = nextMuteTarget
                muteTarget = nextMuteTarget
                muteStep = 0f
            } else {
                gainTarget = target
                gainStep = (gainTarget - gain) / rampSamples
                muteTarget = nextMuteTarget
                muteStep = (muteTarget - muteGain) / rampSamples
            }
            applyLimiter(normalized.limiter)
        }

        private fun applyLimiter(limiter: LimiterSettings) {
            limiterEnabled = limiter.enabled
            ceilingLinear = dbToLinear(limiter.ceilingDb)
            limiterReleaseAlpha = 1f - releaseCoefficient(limiter.releaseMs)
        }

        fun resetState() {
            gain = gainTarget
            gainStep = 0f
            muteGain = muteTarget
            muteStep = 0f
            limiterGain = 1f
            limiterActive = false
            levelDb = FLOOR_DB
            peakHoldDb = FLOOR_DB
            hasTimestamp = false
            lastTimestampUs = 0L
        }

        fun meter(): AudioBusMeter = AudioBusMeter(
            levelDbfs = levelDb,
            peakHoldDbfs = peakHoldDb,
            limiterActive = limiterActive,
            underrunCount = underrunCount,
            overflowCount = overflowCount,
        )
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 32_000
        const val FLOOR_DB = -120f
        const val SAFETY_CEILING_DB = -1f
        const val SAFETY_RELEASE_MS = 80f
        private const val PCM_MAX = 32_767
        private const val PCM_FULL_SCALE = 32_768f
        private const val PCM16_STEREO_BYTES = 4
        private const val PEAK_HOLD_DECAY_DB_PER_SECOND = 24f
    }
}
