package com.vivid.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioBusSettingsTest {

    @Test
    fun `bus strips clamp gain and limiter values`() {
        val loud = AudioBusStrip(
            gainDb = 99f,
            muted = true,
            limiter = LimiterSettings(enabled = true, ceilingDb = 5f, releaseMs = 0f),
        ).normalized()
        assertEquals(AudioBusStrip.MAX_GAIN_DB, loud.gainDb)
        assertTrue(loud.muted)
        assertEquals(0f, loud.limiter.ceilingDb)
        assertEquals(5f, loud.limiter.releaseMs)

        val quiet = AudioBusStrip(
            gainDb = Float.NaN,
            limiter = LimiterSettings(ceilingDb = -99f, releaseMs = 9_999f),
        ).normalized()
        assertEquals(AudioBusStrip.MIN_GAIN_DB, quiet.gainDb)
        assertEquals(-12f, quiet.limiter.ceilingDb)
        assertEquals(2_000f, quiet.limiter.releaseMs)
    }

    @Test
    fun `built-in bus presets carry the documented mixes`() {
        assertEquals(0f, AudioBusPresetId.BALANCED.mix!!.microphone.gainDb)
        assertEquals(0f, AudioBusPresetId.BALANCED.mix!!.media.gainDb)
        assertEquals(0f, AudioBusPresetId.BALANCED.mix!!.cues.gainDb)
        val mic = AudioBusPresetId.MIC_PRIORITY.mix!!
        assertEquals(3f, mic.microphone.gainDb)
        assertEquals(-6f, mic.media.gainDb)
        assertEquals(-6f, mic.cues.gainDb)
        val media = AudioBusPresetId.MEDIA_PRIORITY.mix!!
        assertEquals(-3f, media.microphone.gainDb)
        assertEquals(3f, media.media.gainDb)
        assertEquals(0f, media.cues.gainDb)
        assertEquals(-1f, mic.microphone.limiter.ceilingDb)
        val silence = AudioBusPresetId.SILENCE.mix!!
        assertTrue(silence.microphone.muted && silence.media.muted && silence.cues.muted)
        assertTrue(AudioBusPresetId.SILENCE.mix != AudioBusPresetId.BALANCED.mix)
    }

    @Test
    fun `selecting a bus preset applies the mix and mirrors the microphone mute`() {
        val document = AudioBusPresets.applySelection(
            AudioChainDocument(),
            AudioBusPresetId.MEDIA_PRIORITY.key,
        )
        assertEquals(AudioBusPresetId.MEDIA_PRIORITY.key, document.busPresetId)
        assertEquals(3f, document.busMix.media.gainDb)
        assertFalse(document.muted)

        val silent = AudioBusPresets.applySelection(document, AudioBusPresetId.SILENCE.key)
        assertEquals(AudioBusPresetId.SILENCE.key, silent.busPresetId)
        assertTrue(silent.muted)
        assertTrue(silent.busMix.microphone.muted)
        assertTrue(silent.normalized().muted)

        val custom = AudioBusPresets.applySelection(silent, AudioBusPresetId.CUSTOM.key)
        assertEquals(AudioBusPresetId.CUSTOM.key, custom.busPresetId)
        assertTrue(custom.busMix.microphone.muted)
    }

    @Test
    fun `editing a bus strip selects custom and keeps other strips`() {
        val selected = AudioBusPresets.applySelection(AudioChainDocument(), AudioBusPresetId.MIC_PRIORITY.key)
        val edited = AudioBusPresets.withStrip(
            selected,
            AudioBus.MEDIA,
            selected.busMix.media.copy(gainDb = -12f, muted = true),
        )
        assertEquals(AudioBusPresetId.CUSTOM.key, edited.busPresetId)
        assertEquals(-12f, edited.busMix.media.gainDb)
        assertTrue(edited.busMix.media.muted)
        assertEquals(3f, edited.busMix.microphone.gainDb)
        assertFalse(edited.muted)

        val micMuted = AudioBusPresets.withStrip(
            edited,
            AudioBus.MICROPHONE,
            edited.busMix.microphone.copy(muted = true),
        )
        assertTrue(micMuted.muted)
        assertTrue(micMuted.busMix.microphone.muted)
    }

    @Test
    fun `user bus presets upsert apply and delete with bounded names`() {
        val mix = AudioBusMix(
            microphone = AudioBusStrip(gainDb = 2f),
            media = AudioBusStrip(gainDb = -4f),
            cues = AudioBusStrip(gainDb = -1f),
        )
        val document = AudioBusPresets.upsertUserPreset(
            AudioChainDocument(),
            AudioBusUserPreset(id = "b123", name = "  Event  ".padEnd(60, 'x'), mix = mix),
        )
        val saved = document.userBusPresets.single()
        assertEquals("b123", saved.id)
        assertEquals(AudioBusUserPreset.MAX_NAME_LENGTH, saved.name.length)
        assertEquals("user:b123", document.busPresetId)
        assertEquals(mix.normalized(), document.busMix)

        val selectedAgain = AudioBusPresets.applySelection(
            document.copy(busPresetId = AudioBusPresetId.BALANCED.key, busMix = AudioBusMix()),
            "user:b123",
        )
        assertEquals("user:b123", selectedAgain.busPresetId)
        assertEquals(mix.normalized(), selectedAgain.busMix)

        val edited = AudioBusPresets.upsertUserPreset(
            document,
            AudioBusUserPreset(id = "b123", name = "Updated", mix = AudioBusMix()),
        )
        assertEquals(1, edited.userBusPresets.size)
        assertEquals("Updated", edited.userBusPresets.single().name)

        val deleted = AudioBusPresets.deleteUserPreset(edited, "b123")
        assertTrue(deleted.userBusPresets.isEmpty())
        assertEquals(AudioBusPresetId.CUSTOM.key, deleted.busPresetId)
        assertTrue(deleted.normalized().busMix.media.limiter.enabled)
    }

    @Test
    fun `unknown preset ids fall back to custom and keep bus values`() {
        val mix = AudioBusMix(media = AudioBusStrip(gainDb = 7f))
        val document = AudioChainDocument(
            busMix = mix,
            busPresetId = "future-preset",
            userBusPresets = listOf(AudioBusUserPreset("b1", "One", AudioBusMix())),
        ).normalized()
        assertEquals(AudioBusPresetId.CUSTOM.key, document.busPresetId)
        assertEquals(7f, document.busMix.media.gainDb)
        assertTrue(document.userBusPresets.single().id == "b1")

        val missingUser = AudioChainDocument(busPresetId = "user:missing").normalized()
        assertEquals(AudioBusPresetId.CUSTOM.key, missingUser.busPresetId)
        assertFalse(AudioBusPresets.canSelect(AudioChainDocument(), "user:missing"))
        assertTrue(AudioBusPresets.canSelect(AudioChainDocument(), AudioBusPresetId.BALANCED.key))
    }

    @Test
    fun `normalization caps user bus presets and keeps microphone mute in sync`() {
        val many = (1..12).map { AudioBusUserPreset("b$it", "Preset $it", AudioBusMix()) }
        val normalized = AudioChainDocument(
            userBusPresets = many,
            busMix = AudioBusMix(microphone = AudioBusStrip(muted = true)),
            muted = false,
        ).normalized()
        assertEquals(AudioChainDocument.MAX_USER_BUS_PRESETS, normalized.userBusPresets.size)
        assertTrue(normalized.muted)
        assertTrue(normalized.busMix.microphone.muted)

        val blank = AudioChainDocument(
            userBusPresets = listOf(
                AudioBusUserPreset("", "blank", AudioBusMix()),
                AudioBusUserPreset("dup", "One", AudioBusMix()),
                AudioBusUserPreset("dup", "Two", AudioBusMix()),
            ),
        ).normalized()
        assertEquals(listOf("dup"), blank.userBusPresets.map { it.id })
    }

    @Test
    fun `default microphone mute and bus mix mirror stays consistent`() {
        val legacyStyle = AudioChainDocument(
            busMix = AudioBusMix(microphone = AudioBusStrip(muted = true)),
        ).normalized()
        assertTrue(legacyStyle.muted)
        val unmuted = legacyStyle.copy(
            busMix = legacyStyle.busMix.with(AudioBus.MICROPHONE, AudioBusStrip(muted = false)),
        ).normalized()
        assertFalse(unmuted.muted)
    }
}
