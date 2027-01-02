package com.vivid.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioChainSettingsTest {

    @Test
    fun `defaults disable the chain and preserve quiet room parameters`() {
        val document = AudioChainDocument()
        assertEquals(3, document.schemaVersion)
        assertEquals(0, document.syncOffsetMs)
        assertFalse(document.chainEnabled)
        assertFalse(document.muted)
        assertEquals(AudioChainPresetId.OFF.key, document.presetId)
        assertEquals(AudioChainParameters(), document.parameters.normalized())
        assertEquals(AudioBusMix(), document.busMix)
        assertEquals(AudioBusPresetId.BALANCED.key, document.busPresetId)
    }

    @Test
    fun `built-in presets carry distinct normalized parameters`() {
        val quiet = AudioChainPresetId.QUIET_ROOM.parameters
        val outdoors = AudioChainPresetId.OUTDOORS_WIND.parameters
        val crowd = AudioChainPresetId.LOUD_CROWD.parameters
        assertTrue(quiet.gate.enabled && quiet.agc.enabled && quiet.limiter.enabled)
        assertEquals(-48f, quiet.gate.thresholdDb)
        assertEquals(-18f, quiet.agc.targetDb)
        assertEquals(-1f, quiet.limiter.ceilingDb)
        assertEquals(-38f, outdoors.gate.thresholdDb)
        assertEquals(-1.5f, outdoors.limiter.ceilingDb)
        assertFalse(crowd.gate.enabled)
        assertEquals(12f, crowd.agc.maxCutDb)
        assertTrue(outdoors != quiet && crowd != quiet && outdoors != crowd)
    }

    @Test
    fun `selecting off disables the chain while preset selection enables it`() {
        val document = AudioChainDocument()
        val selected = AudioChainPresets.applySelection(document, AudioChainPresetId.OUTDOORS_WIND.key)
        assertTrue(selected.chainEnabled)
        assertEquals(AudioChainPresetId.OUTDOORS_WIND.key, selected.presetId)
        assertEquals(AudioChainPresetId.OUTDOORS_WIND.parameters, selected.parameters)

        val off = AudioChainPresets.applySelection(selected, AudioChainPresetId.OFF.key)
        assertFalse(off.chainEnabled)
        assertEquals(AudioChainPresetId.OFF.key, off.presetId)
        assertEquals(selected.parameters, off.parameters)

        val reenabled = AudioChainPresets.withChainEnabled(off, true)
        assertTrue(reenabled.chainEnabled)
        assertEquals(AudioChainPresetId.QUIET_ROOM.key, reenabled.presetId)
        assertEquals(AudioChainPresetId.QUIET_ROOM.parameters, reenabled.parameters)
    }

    @Test
    fun `editing parameters selects custom and keeps stored values`() {
        val custom = AudioChainParameters(
            gate = NoiseGateSettings(thresholdDb = -41f),
            agc = AgcSettings(targetDb = -20f),
            limiter = LimiterSettings(ceilingDb = -2f),
        )
        val document = AudioChainPresets.withParameters(AudioChainDocument(), custom)
        assertTrue(document.chainEnabled)
        assertEquals(AudioChainPresetId.CUSTOM.key, document.presetId)
        assertEquals(custom, document.parameters)
    }

    @Test
    fun `user presets apply upsert and delete with bounded names`() {
        val parameters = AudioChainParameters(agc = AgcSettings(targetDb = -22f))
        val document = AudioChainPresets.upsertUserPreset(
            AudioChainDocument(),
            UserAudioPreset(id = "u123", name = "  Studio  ".padEnd(60, 'x'), parameters = parameters),
        )
        val saved = document.userPresets.single()
        assertEquals("u123", saved.id)
        assertEquals(UserAudioPreset.MAX_NAME_LENGTH, saved.name.length)
        assertTrue(saved.name.startsWith("  Studio  ".trim().take(8)))
        assertTrue(document.chainEnabled)
        assertEquals("user:u123", document.presetId)
        assertEquals(parameters.normalized(), document.parameters)

        val selectedAgain = AudioChainPresets.applySelection(document.copy(chainEnabled = false), "user:u123")
        assertTrue(selectedAgain.chainEnabled)
        assertEquals("user:u123", selectedAgain.presetId)
        assertEquals(saved.parameters, selectedAgain.parameters)

        val edited = AudioChainPresets.upsertUserPreset(
            document,
            UserAudioPreset(id = "u123", name = "Updated", parameters = AudioChainParameters()),
        )
        assertEquals(1, edited.userPresets.size)
        assertEquals("Updated", edited.userPresets.single().name)

        val deleted = AudioChainPresets.deleteUserPreset(edited, "u123")
        assertTrue(deleted.userPresets.isEmpty())
        assertEquals(AudioChainPresetId.QUIET_ROOM.key, deleted.presetId)
        assertTrue(deleted.chainEnabled)
    }

    @Test
    fun `normalization clamps values and repairs unknown preset ids`() {
        val wild = AudioChainDocument(
            chainEnabled = true,
            presetId = "future-preset",
            parameters = AudioChainParameters(
                gate = NoiseGateSettings(thresholdDb = Float.NaN, hysteresisDb = -5f, floorDb = 12f),
                agc = AgcSettings(targetDb = 3f, maxBoostDb = 999f, maxCutDb = -2f, attackMs = 0f),
                limiter = LimiterSettings(ceilingDb = Float.POSITIVE_INFINITY, releaseMs = 0f),
            ),
            userPresets = listOf(
                UserAudioPreset("", "blank id", AudioChainParameters()),
                UserAudioPreset("ok", "Valid", AudioChainParameters()),
                UserAudioPreset("ok", "Duplicate", AudioChainParameters()),
            ),
        ).normalized()
        assertTrue(wild.chainEnabled)
        assertEquals(AudioChainPresetId.QUIET_ROOM.key, wild.presetId)
        assertEquals(-80f, wild.parameters.gate.thresholdDb)
        assertEquals(0f, wild.parameters.gate.hysteresisDb)
        assertEquals(-6f, wild.parameters.gate.floorDb)
        assertEquals(-6f, wild.parameters.agc.targetDb)
        assertEquals(24f, wild.parameters.agc.maxBoostDb)
        assertEquals(0f, wild.parameters.agc.maxCutDb)
        assertEquals(10f, wild.parameters.agc.attackMs)
        assertEquals(0f, wild.parameters.limiter.ceilingDb)
        assertEquals(5f, wild.parameters.limiter.releaseMs)
        assertEquals(listOf("ok"), wild.userPresets.map { it.id })
    }

    @Test
    fun `normalization caps user presets and disables chain for off marker`() {
        val many = (1..12).map { UserAudioPreset("id$it", "Preset $it", AudioChainParameters()) }
        val normalized = AudioChainDocument(chainEnabled = true, presetId = "OFF", userPresets = many).normalized()
        assertFalse(normalized.chainEnabled)
        assertEquals(AudioChainDocument.MAX_USER_PRESETS, normalized.userPresets.size)
        assertEquals(AudioChainPresetId.OFF.key, normalized.presetId)
    }

    @Test
    fun `sync offset is clamped to the supported delay range`() {
        assertEquals(0, AudioChainDocument(syncOffsetMs = -25).normalized().syncOffsetMs)
        assertEquals(AudioChainDocument.MAX_SYNC_OFFSET_MS, AudioChainDocument(syncOffsetMs = 9_999).normalized().syncOffsetMs)
        assertEquals(180, AudioChainDocument(syncOffsetMs = 180).normalized().syncOffsetMs)
    }
}
