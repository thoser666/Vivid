package com.vivid.feature.streaming.compositor.audio

import com.pedro.encoder.Frame
import com.vivid.core.data.AgcSettings
import com.vivid.core.data.AudioBusMix
import com.vivid.core.data.AudioBusStrip
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainParameters
import com.vivid.core.data.AudioChainPresetId
import com.vivid.core.data.LimiterSettings
import com.vivid.core.data.MicBypassReason
import com.vivid.core.data.NoiseGateSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class MicrophoneAudioProcessorTest {
    private val quietGate = NoiseGateSettings(enabled = false)
    private val quietAgc = AgcSettings(enabled = false)
    private val quietLimiter = LimiterSettings(enabled = false)
    private val allOff = AudioChainParameters(gate = quietGate, agc = quietAgc, limiter = quietLimiter)

    private fun withMicMute(document: AudioChainDocument, muted: Boolean): AudioChainDocument = document.copy(
        busMix = AudioBusMix(microphone = AudioBusStrip(muted = muted)),
    )

    private fun pcm(left: Int, right: Int = left): ByteArray =
        byteArrayOf(
            (left and 0xFF).toByte(),
            ((left shr 8) and 0xFF).toByte(),
            (right and 0xFF).toByte(),
            ((right shr 8) and 0xFF).toByte(),
        )

    private fun frame(left: Int, right: Int = left, timestamp: Long = 10L, repeat: Int = 1): Frame {
        val bytes = ByteArray(4 * repeat)
        for (i in 0 until repeat) {
            val one = pcm(left, right)
            System.arraycopy(one, 0, bytes, i * 4, 4)
        }
        return Frame(bytes, 0, bytes.size, timestamp)
    }

    private fun samples(frame: Frame): List<Int> {
        val out = mutableListOf<Int>()
        val b = frame.buffer
        var i = frame.offset
        while (i + 1 < frame.offset + frame.size) {
            out += ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF))
            i += 2
        }
        return out
    }

    private fun dbToAmplitude(db: Float): Int = (10f.pow(db / 20f) * 32_767f).roundToInt()

    private fun enabled(params: AudioChainParameters = allOff): AudioChainDocument =
        AudioChainDocument(
            chainEnabled = true,
            presetId = AudioChainPresetId.CUSTOM.key,
            parameters = params,
        )

    @Test
    fun `bypass with chain disabled returns the exact original frame`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(AudioChainDocument())
        val input = frame(12_345, -9_876)
        val before = input.buffer.copyOf()
        val output = processor.process(input)
        assertSame(input, output)
        assertTrue(before.contentEquals(input.buffer))
        assertEquals(MicBypassReason.CHAIN_DISABLED, processor.snapshot().bypassReason)
        assertEquals(-8.48f, processor.snapshot().levelDbfs, 0.1f)
    }

    @Test
    fun `bypass still reports the post-mute level and peak hold`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(AudioChainDocument())
        val output = processor.process(frame(16_384))
        assertEquals(-6.02f, processor.snapshot().levelDbfs, 0.1f)
        assertEquals(-6.02f, processor.snapshot().peakHoldDbfs, 0.1f)
        assertTrue(samples(output).all { it == 16_384 })
    }

    @Test
    fun `mute emits zero pcm with the same size and timestamp and does not tear down`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(
            AudioChainDocument(
                chainEnabled = true,
                presetId = "QUIET_ROOM",
                busMix = AudioBusMix(microphone = AudioBusStrip(muted = true)),
            ),
        )
        val input = frame(18_000, -18_000, timestamp = 987_654L, repeat = 5)
        val output = processor.process(input)
        assertNotSame(input, output)
        assertEquals(input.size, output.size)
        assertEquals(987_654L, output.timeStamp)
        assertTrue(samples(output).all { it == 0 })
        val state = processor.snapshot()
        assertTrue(state.muted)
        assertEquals(-120f, state.levelDbfs)
        assertFalse(state.gateOpen)
        assertEquals(0f, state.agcGainDb)
        assertFalse(state.limiterActive)
    }

    @Test
    fun `unmute resets filters and applies a 10 ms fade in with agc at zero db`() {
        val params = AudioChainParameters(
            gate = quietGate,
            agc = AgcSettings(
                enabled = true,
                targetDb = -6f,
                maxBoostDb = 12f,
                maxCutDb = 6f,
                attackMs = 10f,
                releaseMs = 10f,
            ),
            limiter = quietLimiter,
        )
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(params))
        // Drive AGC down with a loud signal first.
        repeat(20) { processor.process(frame(32_000, timestamp = it.toLong(), repeat = 160)) }
        assertTrue(processor.snapshot().agcGainDb < -0.1f)
        processor.configure(withMicMute(enabled(params), true))
        processor.process(frame(32_000))
        processor.configure(withMicMute(enabled(params), false))
        assertEquals(0f, processor.snapshot().agcGainDb)
        // 10 ms at 32 kHz = 320 stereo frames; first frame is strongly faded.
        val first = processor.process(frame(16_000, timestamp = 100L))
        val firstSample = samples(first)[0]
        assertTrue(abs(firstSample) < 500, "first sample should be faded in, was $firstSample")
        val afterFade = processor.process(frame(16_000, timestamp = 101L, repeat = 400))
        val steady = samples(afterFade).last()
        assertTrue(steady > 14_000, "fade-in should finish within 10 ms, was $steady")
    }

    @Test
    fun `gate uses hysteresis and hold before closing`() {
        val gate = NoiseGateSettings(
            enabled = true,
            thresholdDb = -48f,
            hysteresisDb = 6f,
            attackMs = 1f,
            holdMs = 100f,
            releaseMs = 10f,
            floorDb = -30f,
        )
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(allOff.copy(gate = gate)))
        // -51 dB lies between open (-48) and close (-54) thresholds.
        processor.process(frame(dbToAmplitude(-51f), timestamp = 1L))
        assertFalse(processor.snapshot().gateOpen, "gate must not open below threshold")
        // Open at -40 dB.
        processor.process(frame(dbToAmplitude(-40f), timestamp = 2L))
        assertTrue(processor.snapshot().gateOpen)
        // Still above close threshold, so it stays open even without signal hold.
        processor.process(frame(dbToAmplitude(-51f), timestamp = 3L))
        assertTrue(processor.snapshot().gateOpen)
        // Below close threshold, but hold (100 ms) keeps it open.
        processor.process(frame(dbToAmplitude(-70f), timestamp = 4L, repeat = 1_280)) // 40 ms
        assertTrue(processor.snapshot().gateOpen)
        processor.process(frame(dbToAmplitude(-70f), timestamp = 5L, repeat = 1_280)) // 80 ms
        assertTrue(processor.snapshot().gateOpen)
        processor.process(frame(dbToAmplitude(-70f), timestamp = 6L, repeat = 1_280)) // 120 ms
        assertFalse(processor.snapshot().gateOpen)
    }

    @Test
    fun `closed gate applies floor attenuation and freezes agc`() {
        val gate = NoiseGateSettings(
            enabled = true,
            thresholdDb = -30f,
            hysteresisDb = 6f,
            attackMs = 1f,
            holdMs = 0f,
            releaseMs = 1f,
            floorDb = -30f,
        )
        val agc = AgcSettings(
            enabled = true,
            targetDb = -18f,
            maxBoostDb = 12f,
            maxCutDb = 6f,
            attackMs = 10f,
            releaseMs = 10f,
        )
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(AudioChainParameters(gate = gate, agc = agc, limiter = quietLimiter)))
        // Quiet signal below gate threshold: gate stays closed, AGC remains at 0 dB.
        val quiet = processor.process(frame(dbToAmplitude(-50f), repeat = 400, timestamp = 1L))
        assertFalse(processor.snapshot().gateOpen)
        assertEquals(0f, processor.snapshot().agcGainDb)
        val peak = samples(quiet).maxOf { abs(it) } / 32_768f
        val inputPeak = dbToAmplitude(-50f) / 32_768f
        val attenuationDb = 20f * kotlin.math.log10(peak / inputPeak)
        assertEquals(-30f, attenuationDb, 1f)
    }

    @Test
    fun `agc respects boost and cut bounds and stereo linked gain`() {
        val agc = AgcSettings(
            enabled = true,
            targetDb = -18f,
            maxBoostDb = 12f,
            maxCutDb = 6f,
            attackMs = 5f,
            releaseMs = 5f,
        )
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(allOff.copy(agc = agc)))
        repeat(400) { processor.process(frame(dbToAmplitude(-30f), timestamp = it.toLong(), repeat = 32)) }
        val gain = processor.snapshot().agcGainDb
        assertTrue(gain in 11.5f..12.01f, "boost gain $gain should approach +12 dB")
        repeat(400) { processor.process(frame(32_000, timestamp = it.toLong(), repeat = 32)) }
        val cut = processor.snapshot().agcGainDb
        assertTrue(cut in -6.01f..-5.5f, "cut gain $cut should approach -6 dB")

        // Stereo-linked: same ratio for both channels after gain reduction.
        val out = samples(frame(32_000, 16_000, timestamp = 999L, repeat = 20))
        val pair = out.takeLast(2)
        assertEquals(2.0f, pair[0].toFloat() / pair[1].toFloat(), 0.01f)
    }

    @Test
    fun `limiter guarantees the hard ceiling on every sample`() {
        val limiter = LimiterSettings(enabled = true, ceilingDb = -1f, releaseMs = 50f)
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(allOff.copy(limiter = limiter)))
        val ceilingLinear = 10f.pow(-1f / 20f)
        val upper = kotlin.math.floor(ceilingLinear * 32_767f).toInt()
        val loud = processor.process(frame(32_767, -32_768, timestamp = 1L, repeat = 64))
        assertTrue(samples(loud).all { abs(it) <= upper }, "all samples must not exceed ceiling $upper")
        assertTrue(processor.snapshot().limiterActive)
        // Burst after release still clamped immediately.
        repeat(30) { processor.process(frame(0, 0, timestamp = 2L + it, repeat = 32)) }
        val burst = processor.process(frame(32_767, 32_767, timestamp = 50L, repeat = 8))
        assertTrue(samples(burst).all { abs(it) <= upper })
    }

    @Test
    fun `packet boundaries and trailing bytes do not break alignment`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(AudioChainParameters(gate = quietGate, agc = quietAgc, limiter = quietLimiter)))
        val bytes = pcm(1_000, -1_000) + pcm(2_000, -2_000)
        val first = Frame(bytes, 0, 4, 1L)
        val second = Frame(bytes, 4, 4, 2L)
        assertTrue(samples(processor.process(first)).isNotEmpty())
        assertTrue(samples(processor.process(second)).isNotEmpty())
        val odd = Frame(byteArrayOf(1, 2, 3, 4, 5), 0, 5, 3L)
        val out = processor.process(odd)
        assertEquals(5, out.size)
        assertEquals(5, out.buffer[4].toInt())
    }

    @Test
    fun `processing remains bounded for invalid frame bounds`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled())
        val invalid = Frame(ByteArray(4), 2, 10, 1L)
        assertSame(invalid, processor.process(invalid))
    }

    @Test
    fun `sync offset delays microphone audio by exact sample frames when bypassed`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(AudioChainDocument(syncOffsetMs = 10))
        // 10 ms at 32 kHz = 320 stereo frames; the ring is pre-filled with silence.
        val silence = processor.process(frame(1_000, timestamp = 1L, repeat = 320))
        assertEquals(640, samples(silence).size)
        assertTrue(samples(silence).all { it == 0 })
        val delayed = processor.process(frame(2_000, timestamp = 2L, repeat = 320))
        assertTrue(samples(delayed).all { it == 1_000 })
        assertEquals(2L, delayed.timeStamp)
        val next = processor.process(frame(3_000, timestamp = 3L, repeat = 1))
        assertEquals(2_000, samples(next)[0])
    }

    @Test
    fun `sync offset applies after the chain and measures input level immediately`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(enabled(allOff).copy(syncOffsetMs = 1))
        val first = processor.process(frame(1_000, timestamp = 1L, repeat = 32))
        assertTrue(samples(first).all { it == 0 })
        assertEquals(-30.3f, processor.snapshot().levelDbfs, 0.2f)
        val second = processor.process(frame(2_000, timestamp = 2L, repeat = 32))
        assertTrue(samples(second).all { it == 1_000 })
        assertEquals(-24.3f, processor.snapshot().levelDbfs, 0.2f)
    }

    @Test
    fun `sync offset buffer resets on source change and mute`() {
        val processor = MicrophoneAudioProcessor()
        processor.configure(AudioChainDocument(syncOffsetMs = 1))
        assertTrue(samples(processor.process(frame(1_000, timestamp = 1L, repeat = 32))).all { it == 0 })
        processor.resetForSource()
        assertTrue(samples(processor.process(frame(2_000, timestamp = 2L, repeat = 32))).all { it == 0 })
        assertTrue(samples(processor.process(frame(3_000, timestamp = 3L, repeat = 32))).all { it == 2_000 })

        processor.configure(
            AudioChainDocument(
                syncOffsetMs = 1,
                busMix = AudioBusMix(microphone = AudioBusStrip(muted = true)),
            ),
        )
        val muted = processor.process(frame(4_000, timestamp = 4L, repeat = 32))
        assertTrue(samples(muted).all { it == 0 })
        processor.configure(
            AudioChainDocument(
                syncOffsetMs = 1,
                busMix = AudioBusMix(microphone = AudioBusStrip(muted = false)),
            ),
        )
        assertTrue(samples(processor.process(frame(5_000, timestamp = 5L, repeat = 32))).all { it == 0 })
        assertTrue(samples(processor.process(frame(6_000, timestamp = 6L, repeat = 32))).all { it == 5_000 })
    }

    private fun Float.pow(other: Float): Float = Math.pow(toDouble(), other.toDouble()).toFloat()
}
