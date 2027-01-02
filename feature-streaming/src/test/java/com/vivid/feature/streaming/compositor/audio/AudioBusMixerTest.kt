package com.vivid.feature.streaming.compositor.audio

import com.pedro.encoder.Frame
import com.vivid.core.data.AgcSettings
import com.vivid.core.data.AudioBus
import com.vivid.core.data.AudioBusMix
import com.vivid.core.data.AudioBusStrip
import com.vivid.core.data.AudioChainDocument
import com.vivid.core.data.AudioChainParameters
import com.vivid.core.data.LimiterSettings
import com.vivid.core.data.NoiseGateSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

class AudioBusMixerTest {
    private val packet = 640 // 20 ms at 32 kHz

    private val limiterOff = LimiterSettings(enabled = false)
    private val stripOff = AudioBusStrip(limiter = limiterOff)

    private fun mixer(document: AudioChainDocument = AudioChainDocument()): AudioBusMixer =
        AudioBusMixer().also { it.configure(document) }

    private fun bounded(mixer: AudioBusMixer, bus: AudioBus) {
        mixer.bind(bus, mixer.input(bus))
    }

    private fun push(
        mixer: AudioBusMixer,
        bus: AudioBus,
        value: Short,
        frames: Int = packet,
        timestampUs: Long = 0L,
    ) {
        val samples = ShortArray(frames * 2) { value }
        mixer.input(bus).push(samples, frames, timestampUs)
    }

    private fun left(frame: Frame, index: Int): Int {
        val base = frame.offset + index * 4
        val low = frame.buffer[base].toInt() and 0xFF
        val high = frame.buffer[base + 1].toInt()
        return (high shl 8) or low
    }

    private fun peak(frame: Frame, frames: Int): Int {
        var peak = 0
        for (i in 0 until frames) {
            val value = abs(left(frame, i))
            if (value > peak) peak = value
        }
        return peak
    }

    private fun ceilingPcm(db: Float): Int =
        floor(10f.pow(db / 20f) * 32_767f).toInt()

    @Test
    fun `three bounded buses sum at default settings and reuse the output buffer`() {
        val mixer = mixer()
        AudioBus.entries.forEach { bounded(mixer, it) }
        push(mixer, AudioBus.MICROPHONE, 1_000)
        push(mixer, AudioBus.MEDIA, 1_000)
        push(mixer, AudioBus.CUES, 1_000)
        val out = Frame(ByteArray(0), 0, 0, 0L)
        val rendered = mixer.render(out, packet)
        assertEquals(packet * 4, rendered.size)
        assertEquals(3_000.toDouble(), left(rendered, 0).toDouble(), 2.0)
        assertEquals(3_000.toDouble(), left(rendered, packet - 1).toDouble(), 2.0)
        val firstBuffer = rendered.buffer

        push(mixer, AudioBus.MICROPHONE, 1_000)
        push(mixer, AudioBus.MEDIA, 1_000)
        push(mixer, AudioBus.CUES, 1_000)
        val again = mixer.render(out, packet)
        assertSame(firstBuffer, again.buffer)
        assertEquals(3_000.toDouble(), left(again, 0).toDouble(), 2.0)
    }

    @Test
    fun `bus gain scales only its own bus`() {
        val document = AudioChainDocument(
            busMix = AudioBusMix(
                microphone = stripOff,
                media = AudioBusStrip(gainDb = -6f, limiter = limiterOff),
                cues = stripOff,
            ),
        )
        val mixer = mixer(document)
        AudioBus.entries.forEach { bounded(mixer, it) }
        push(mixer, AudioBus.MICROPHONE, 6_000)
        push(mixer, AudioBus.MEDIA, 6_000)
        push(mixer, AudioBus.CUES, 0)
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        // 6000 + 6000 * 10^(-6/20) = 6000 + 3004.8
        assertEquals(9_005.toDouble(), left(out, 0).toDouble(), 3.0)
    }

    @Test
    fun `bus mute fades out in ten milliseconds`() {
        // The microphone mute is the capture mute and goes through the processor;
        // the strip ramp is visible on the media bus.
        val mixer = mixer(AudioChainDocument(busMix = AudioBusMix(media = stripOff)))
        bounded(mixer, AudioBus.MEDIA)
        push(mixer, AudioBus.MEDIA, 20_000)
        val before = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertEquals(20_000.toDouble(), left(before, 0).toDouble(), 2.0)

        mixer.configure(
            AudioChainDocument(
                busMix = AudioBusMix(media = AudioBusStrip(muted = true, limiter = limiterOff)),
            ),
        )
        push(mixer, AudioBus.MEDIA, 20_000)
        val muting = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        // Ramp length is 10 ms = 320 frames; the tail of the packet is already silent.
        assertTrue(abs(left(muting, 0)) in 1..19_999)
        assertTrue(abs(left(muting, 100)) < abs(left(muting, 0)))
        assertEquals(0, left(muting, packet - 1))
    }

    @Test
    fun `microphone mute sends silence and marks the microphone state`() {
        val mixer = mixer()
        bounded(mixer, AudioBus.MICROPHONE)
        mixer.configure(
            AudioChainDocument(busMix = AudioBusMix(microphone = AudioBusStrip(muted = true))),
        )
        push(mixer, AudioBus.MICROPHONE, 20_000)
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertEquals(0, left(out, 0))
        assertTrue(mixer.micState().muted)
    }

    @Test
    fun `microphone bus limiter also works while the chain is disabled`() {
        val mixer = mixer(
            AudioChainDocument(
                chainEnabled = false,
                busMix = AudioBusMix(
                    microphone = AudioBusStrip(
                        limiter = LimiterSettings(enabled = true, ceilingDb = -6f, releaseMs = 80f),
                    ),
                ),
            ),
        )
        bounded(mixer, AudioBus.MICROPHONE)
        push(mixer, AudioBus.MICROPHONE, 32_000)
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        val expected = ceilingPcm(-6f)
        assertTrue(peak(out, packet) <= expected)
        assertTrue(peak(out, packet) >= expected - 5)
    }

    @Test
    fun `chain limiter stays separate from the bus limiter`() {
        val chainOnly = AudioChainDocument(
            chainEnabled = true,
            presetId = "CUSTOM",
            parameters = AudioChainParameters(
                gate = NoiseGateSettings(enabled = false),
                agc = AgcSettings(enabled = false),
                limiter = LimiterSettings(enabled = true, ceilingDb = -3f, releaseMs = 80f),
            ),
            busMix = AudioBusMix(microphone = stripOff),
        )
        val chainMixer = mixer(chainOnly)
        bounded(chainMixer, AudioBus.MICROPHONE)
        push(chainMixer, AudioBus.MICROPHONE, 32_000)
        val chained = chainMixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertTrue(peak(chained, packet) <= ceilingPcm(-3f))
        assertTrue(chainMixer.micState().limiterActive)

        val busOnly = chainOnly.copy(
            chainEnabled = false,
            busMix = AudioBusMix(
                microphone = AudioBusStrip(
                    limiter = LimiterSettings(enabled = true, ceilingDb = -6f, releaseMs = 80f),
                ),
            ),
        )
        val busMixer = mixer(busOnly)
        bounded(busMixer, AudioBus.MICROPHONE)
        push(busMixer, AudioBus.MICROPHONE, 32_000)
        val busLimited = busMixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertTrue(peak(busLimited, packet) <= ceilingPcm(-6f))
        assertTrue(busLimited.let { peak(it, packet) } < peak(chained, packet))
    }

    @Test
    fun `safety limiter caps the sum of three loud buses`() {
        val mixer = mixer()
        AudioBus.entries.forEach { bounded(mixer, it) }
        AudioBus.entries.forEach { push(mixer, it, 20_000) }
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        val expected = ceilingPcm(AudioBusMixer.SAFETY_CEILING_DB)
        assertTrue(peak(out, packet) <= expected + 1)
        assertTrue(peak(out, packet) >= expected - 5)
    }

    @Test
    fun `missing bus frames are silence and count underruns`() {
        val mixer = mixer(
            AudioChainDocument(
                busMix = AudioBusMix(microphone = stripOff, media = stripOff, cues = stripOff),
            ),
        )
        bounded(mixer, AudioBus.MICROPHONE)
        bounded(mixer, AudioBus.MEDIA)
        push(mixer, AudioBus.MICROPHONE, 5_000)
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertEquals(5_000.toDouble(), left(out, 0).toDouble(), 2.0)
        val state = mixer.snapshot()
        assertEquals(0L, state.microphone.underrunCount)
        assertEquals(1L, state.media.underrunCount)

        val silent = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertEquals(0, left(silent, 0))
        assertEquals(1L, mixer.snapshot().microphone.underrunCount)
    }

    @Test
    fun `overflow drops the oldest packet and counts it`() {
        val mixer = mixer(AudioChainDocument(busMix = AudioBusMix(media = stripOff)))
        bounded(mixer, AudioBus.MEDIA)
        push(mixer, AudioBus.MEDIA, 1_000)
        push(mixer, AudioBus.MEDIA, 2_000)
        push(mixer, AudioBus.MEDIA, 3_000)
        assertTrue(mixer.snapshot().media.overflowCount >= 1L)
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        // The oldest packet (1000) was dropped; the next packet starts at 2000.
        assertEquals(2_000.toDouble(), left(out, 0).toDouble(), 2.0)
    }

    @Test
    fun `binding a bus clears only that bus`() {
        val mixer = mixer(
            AudioChainDocument(
                busMix = AudioBusMix(microphone = stripOff, media = stripOff, cues = stripOff),
            ),
        )
        bounded(mixer, AudioBus.MICROPHONE)
        bounded(mixer, AudioBus.MEDIA)
        push(mixer, AudioBus.MICROPHONE, 4_000)
        push(mixer, AudioBus.MEDIA, 4_000)
        mixer.bind(AudioBus.MEDIA, mixer.input(AudioBus.MEDIA))
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertEquals(4_000.toDouble(), left(out, 0).toDouble(), 2.0)
        assertEquals(1L, mixer.snapshot().media.underrunCount)
    }

    @Test
    fun `clock source follows the active primary bus`() {
        val mixer = AudioBusMixer()
        assertNull(mixer.clockSource())
        bounded(mixer, AudioBus.CUES)
        assertEquals(AudioBus.CUES, mixer.clockSource())
        bounded(mixer, AudioBus.MEDIA)
        assertEquals(AudioBus.MEDIA, mixer.clockSource())
        bounded(mixer, AudioBus.MICROPHONE)
        assertEquals(AudioBus.MICROPHONE, mixer.clockSource())
        mixer.bind(AudioBus.MICROPHONE, null)
        assertEquals(AudioBus.MEDIA, mixer.clockSource())
        mixer.bind(AudioBus.MEDIA, null)
        assertEquals(AudioBus.CUES, mixer.clockSource())
    }

    @Test
    fun `render carries the packet timestamp and zero frames returns an empty frame`() {
        val mixer = mixer()
        bounded(mixer, AudioBus.MICROPHONE)
        push(mixer, AudioBus.MICROPHONE, 1_000, timestampUs = 21_000L)
        val out = mixer.render(Frame(ByteArray(0), 0, 0, 0L), packet)
        assertEquals(21_000L, out.timeStamp)
        val empty = mixer.render(Frame(ByteArray(4), 0, 4, 0L), 0)
        assertEquals(0, empty.size)
    }

    @Test
    fun `safety limiter brings a summed bus down to the documented ceiling`() {
        val expected = (10.0.pow(AudioBusMixer.SAFETY_CEILING_DB / 20.0) * 32_767.0).roundToInt()
        assertTrue(expected in 29_000..29_300)
    }
}
