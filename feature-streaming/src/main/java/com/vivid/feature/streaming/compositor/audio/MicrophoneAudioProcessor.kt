package com.vivid.feature.streaming.compositor.audio

import com.pedro.encoder.Frame
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainParameters
import com.vivid.core.data.MicAudioState
import com.vivid.core.data.MicBypassReason
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin microphone chain (#583/#483):
 * `PCM16 stereo -> Mute -> Level tap -> Gate -> AGC -> Limiter -> Sync-Offset -> PCM16`.
 *
 * Processing is stereo-linked and float internally. The output buffer and
 * [Frame] are reused so steady-state audio delivery does not allocate per
 * packet. All calls must be serialized by the caller (the router's delivery
 * lock). Bypass with the chain and sync offset disabled returns the original
 * frame untouched.
 */
internal class MicrophoneAudioProcessor(
    private val sampleRate: Int = 32_000,
) {
    private var document = AudioChainDocument()
    private var parameters = AudioChainParameters()
    private var chainEnabled = false
    private var muted = false

    private var gateOpen = false
    private var gateHoldMs = 0f
    private var gateGain = 1f
    private var agcGainDb = 0f
    private var limiterGain = 1f
    private var limiterActive = false
    private var fadeInRemaining = 0
    private val fadeInSamples = (sampleRate / 100).coerceAtLeast(1) // 10 ms

    private var levelDb = FLOOR_DB
    private var peakHoldDb = FLOOR_DB

    private var outputBuffer = ByteArray(0)
    private val outputFrame = Frame(ByteArray(0), 0, 0, 0L)

    private var delaySamples = 0
    private var delayRing = ByteArray(0)
    private var delayPosition = 0
    private var delayOutputBuffer = ByteArray(0)
    private val delayScratch = ByteArray(STEREO_FRAME_BYTES)

    val currentDocument: AudioChainDocument get() = document

    fun configure(next: AudioChainDocument) {
        val normalized = next.normalized()
        val wasMuted = muted
        val paramsChanged = normalized.parameters != parameters
        val chainChanged = normalized.chainEnabled != chainEnabled
        val muteChanged = normalized.muted != muted
        document = normalized
        parameters = normalized.parameters
        chainEnabled = normalized.chainEnabled
        muted = normalized.muted
        val nextDelaySamples = (normalized.syncOffsetMs.toLong() * sampleRate / 1_000L).toInt()
        if (nextDelaySamples != delaySamples) {
            delaySamples = nextDelaySamples
            delayRing = if (delaySamples > 0) ByteArray(delaySamples * STEREO_FRAME_BYTES) else ByteArray(0)
            resetDelay()
        }
        if (chainChanged || paramsChanged) resetFilters()
        if (muteChanged) {
            resetFilters()
            resetDelay()
            if (wasMuted && !muted) fadeInRemaining = fadeInSamples
        }
        if (muted) {
            levelDb = FLOOR_DB
            peakHoldDb = FLOOR_DB
            gateOpen = false
            agcGainDb = 0f
            limiterActive = false
        }
    }

    /** Source changes drop filter memory and buffered delay audio but leave mute intact. */
    fun resetForSource() {
        resetFilters()
        resetDelay()
        levelDb = FLOOR_DB
        peakHoldDb = FLOOR_DB
    }

    private fun resetDelay() {
        delayPosition = 0
        if (delayRing.isNotEmpty()) delayRing.fill(0)
    }

    private fun resetFilters() {
        gateOpen = false
        gateHoldMs = 0f
        gateGain = if (parameters.gate.enabled) dbToLinear(parameters.gate.floorDb) else 1f
        agcGainDb = 0f
        limiterGain = 1f
        limiterActive = false
        fadeInRemaining = 0
    }

    fun process(frame: Frame): Frame {
        val buffer = frame.buffer
        val offset = frame.offset
        val size = frame.size
        if (offset < 0 || size < 0 || offset > buffer.size - size) return frame
        val timestamp = frame.timeStamp
        if (muted) {
            levelDb = FLOOR_DB
            peakHoldDb = FLOOR_DB
            gateOpen = false
            agcGainDb = 0f
            limiterActive = false
            return writeZeroFrame(size, timestamp)
        }
        val inputPeak = measurePeak(buffer, offset, size)
        val inputLevel = linearToDb(inputPeak)
        val packetFrames = size / STEREO_FRAME_BYTES
        val packetMs = if (packetFrames > 0) packetFrames * 1_000f / sampleRate else 0f
        levelDb = inputLevel
        peakHoldDb = max(inputLevel, peakHoldDb - PEAK_HOLD_DECAY_DB_PER_SECOND * packetMs / 1_000f)
            .coerceIn(FLOOR_DB, 0f)
        if (!chainEnabled) {
            gateOpen = false
            agcGainDb = 0f
            limiterActive = false
            return if (delaySamples > 0) applyDelay(buffer, offset, size, timestamp) else frame
        }
        val processed = processChain(frame, buffer, offset, size, timestamp, packetMs)
        if (delaySamples <= 0 || processed !== outputFrame) return processed
        return applyDelay(processed.buffer, processed.offset, processed.size, timestamp)
    }

    /** Adds a fixed PCM16 stereo delay after the gain chain without allocating per packet. */
    private fun applyDelay(input: ByteArray, offset: Int, size: Int, timestamp: Long): Frame {
        ensureDelayOutput(size)
        val completeEnd = offset + (size / STEREO_FRAME_BYTES) * STEREO_FRAME_BYTES
        var index = offset
        var out = 0
        while (index + STEREO_FRAME_BYTES <= completeEnd) {
            val ringIndex = delayPosition * STEREO_FRAME_BYTES
            System.arraycopy(delayRing, ringIndex, delayScratch, 0, STEREO_FRAME_BYTES)
            System.arraycopy(input, index, delayRing, ringIndex, STEREO_FRAME_BYTES)
            System.arraycopy(delayScratch, 0, delayOutputBuffer, out, STEREO_FRAME_BYTES)
            index += STEREO_FRAME_BYTES
            out += STEREO_FRAME_BYTES
            delayPosition++
            if (delayPosition == delaySamples) delayPosition = 0
        }
        if (index < offset + size) {
            val trailing = offset + size - index
            System.arraycopy(input, index, delayOutputBuffer, out, trailing)
            out += trailing
        }
        outputFrame.buffer = delayOutputBuffer
        outputFrame.offset = 0
        outputFrame.size = size
        outputFrame.timeStamp = timestamp
        return outputFrame
    }

    /** Last-resort muted output for a processing failure; never leaks microphone audio. */
    fun forceMute(frame: Frame): Frame {
        val size = frame.size.coerceAtLeast(0)
        return writeZeroFrame(size, frame.timeStamp)
    }

    private fun processChain(
        original: Frame,
        buffer: ByteArray,
        offset: Int,
        size: Int,
        timestamp: Long,
        packetMs: Float,
    ): Frame {
        val end = offset + size
        updateGate(inputLevel = levelDb, packetMs = packetMs)
        val gate = parameters.gate
        val agc = parameters.agc
        val limiter = parameters.limiter
        val gateTarget = if (gate.enabled && !gateOpen) dbToLinear(gate.floorDb) else 1f
        val gateCoeff = if (gateTarget >= gateGain) timeCoefficient(gate.attackMs) else timeCoefficient(gate.releaseMs)
        val gateAlpha = 1f - gateCoeff

        val agcPassing = !gate.enabled || gateOpen
        val agcTarget = if (agc.enabled && agcPassing && levelDb > FLOOR_DB) {
            (agc.targetDb - levelDb).coerceIn(-agc.maxCutDb, agc.maxBoostDb)
        } else {
            agcGainDb
        }
        val agcAlpha = if (agcTarget <= agcGainDb) 1f - timeCoefficient(agc.attackMs) else 1f - timeCoefficient(agc.releaseMs)
        val agcBounds = -agc.maxCutDb..agc.maxBoostDb

        val ceilingLinear = dbToLinear(limiter.ceilingDb)
        val limiterMaxPcm = if (limiter.enabled) {
            floor(ceilingLinear * PCM_MAX.toFloat()).toInt().coerceIn(1, PCM_MAX)
        } else {
            PCM_MAX
        }
        val limiterAlpha = 1f - timeCoefficient(limiter.releaseMs)

        ensureOutput(size)
        var sourceIndex = offset
        var destIndex = 0
        val completeEnd = offset + (size / STEREO_FRAME_BYTES) * STEREO_FRAME_BYTES
        while (sourceIndex + STEREO_FRAME_BYTES <= completeEnd) {
            val leftRaw = readPcm16(buffer, sourceIndex)
            val rightRaw = readPcm16(buffer, sourceIndex + 2)
            sourceIndex += STEREO_FRAME_BYTES

            var fade = 1f
            if (fadeInRemaining > 0) {
                fade = (fadeInSamples - fadeInRemaining + 1).toFloat() / fadeInSamples
                fadeInRemaining--
            }

            gateGain += (gateTarget - gateGain) * gateAlpha
            gateGain = gateGain.coerceIn(0f, 1f)
            if (agc.enabled) {
                agcGainDb += (agcTarget - agcGainDb) * agcAlpha
                agcGainDb = agcGainDb.coerceIn(agcBounds.start, agcBounds.endInclusive)
            } else {
                agcGainDb = 0f
            }
            val gain = fade * gateGain * dbToLinear(agcGainDb)
            var left = leftRaw / PCM_FULL_SCALE * gain
            var right = rightRaw / PCM_FULL_SCALE * gain

            if (limiter.enabled) {
                val postPeak = max(abs(left), abs(right))
                val desired = if (postPeak > ceilingLinear && postPeak > 0f) ceilingLinear / postPeak else 1f
                if (desired < limiterGain) {
                    limiterGain = desired
                } else {
                    limiterGain += (desired - limiterGain) * limiterAlpha
                    limiterGain = limiterGain.coerceAtMost(1f)
                }
                limiterActive = limiterGain < 0.995f || desired < 1f
                left *= limiterGain
                right *= limiterGain
            } else {
                limiterGain = 1f
                limiterActive = false
            }

            writePcm16(outputBuffer, destIndex, quantize(left, limiterMaxPcm))
            writePcm16(outputBuffer, destIndex + 2, quantize(right, limiterMaxPcm))
            destIndex += STEREO_FRAME_BYTES
        }
        // Preserve an incomplete trailing sample if a driver ever sends one.
        if (sourceIndex < end) {
            val trailing = end - sourceIndex
            System.arraycopy(buffer, sourceIndex, outputBuffer, destIndex, trailing)
            destIndex += trailing
        }
        outputFrame.buffer = outputBuffer
        outputFrame.offset = 0
        outputFrame.size = size
        outputFrame.timeStamp = timestamp
        return if (destIndex == size) outputFrame else original
    }

    private fun updateGate(inputLevel: Float, packetMs: Float) {
        val gate = parameters.gate
        if (!gate.enabled) {
            gateOpen = false
            gateHoldMs = 0f
            return
        }
        val openThreshold = gate.thresholdDb
        val closeThreshold = gate.thresholdDb - gate.hysteresisDb
        if (gateOpen) {
            if (inputLevel < closeThreshold) {
                gateHoldMs += packetMs
                if (gateHoldMs >= gate.holdMs) {
                    gateOpen = false
                    gateHoldMs = 0f
                }
            } else {
                gateHoldMs = 0f
            }
        } else if (inputLevel >= openThreshold) {
            gateOpen = true
            gateHoldMs = 0f
        }
    }

    fun snapshot(): MicAudioState = MicAudioState(
        muted = muted,
        levelDbfs = levelDb,
        peakHoldDbfs = peakHoldDb,
        gateOpen = chainEnabled && parameters.gate.enabled && gateOpen,
        agcGainDb = if (chainEnabled && parameters.agc.enabled) agcGainDb else 0f,
        limiterActive = chainEnabled && parameters.limiter.enabled && limiterActive,
        bypassReason = if (!chainEnabled) MicBypassReason.CHAIN_DISABLED else null,
    )

    fun mutedSnapshotWith(reason: MicBypassReason): MicAudioState =
        snapshot().copy(levelDbfs = FLOOR_DB, peakHoldDbfs = FLOOR_DB, bypassReason = reason)

    private fun writeZeroFrame(size: Int, timestamp: Long): Frame {
        ensureOutput(size)
        outputBuffer.fill(0, 0, size)
        outputFrame.buffer = outputBuffer
        outputFrame.offset = 0
        outputFrame.size = size
        outputFrame.timeStamp = timestamp
        return outputFrame
    }

    private fun ensureOutput(size: Int) {
        if (outputBuffer.size < size) outputBuffer = ByteArray(size)
    }

    private fun ensureDelayOutput(size: Int) {
        if (delayOutputBuffer.size < size) delayOutputBuffer = ByteArray(size)
    }

    private fun measurePeak(buffer: ByteArray, offset: Int, size: Int): Float {
        var peak = 0
        var index = offset
        val end = offset + size
        while (index + 1 < end) {
            val sample = readPcm16(buffer, index)
            val magnitude = if (sample == Short.MIN_VALUE.toInt()) 32768 else abs(sample)
            if (magnitude > peak) peak = magnitude
            index += 2
        }
        return peak / PCM_FULL_SCALE
    }

    private fun timeCoefficient(milliseconds: Float): Float {
        val samples = milliseconds.coerceAtLeast(0.1f) * sampleRate / 1_000f
        return exp(-1.0 / samples).toFloat()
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

    private fun quantize(value: Float, maxPcm: Int): Int {
        if (!value.isFinite()) return 0
        return (value * PCM_MAX.toFloat()).roundToInt().coerceIn(-maxPcm, maxPcm)
    }

    private fun linearToDb(linear: Float): Float =
        if (linear <= 1e-6f) FLOOR_DB else (20f * log10(linear)).coerceIn(FLOOR_DB, 0f)

    private fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

    companion object {
        const val FLOOR_DB = -120f
        private const val PCM_MAX = 32_767
        private const val PCM_FULL_SCALE = 32_768f
        private const val STEREO_FRAME_BYTES = 4
        private const val PEAK_HOLD_DECAY_DB_PER_SECOND = 24f
    }
}
