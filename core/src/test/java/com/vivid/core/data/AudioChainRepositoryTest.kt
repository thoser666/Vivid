package com.vivid.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AudioChainRepositoryTest {

    private class FakeDataStore(initial: Preferences = preferencesOf()) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }

        fun raw(): Preferences = state.value
    }

    private fun repository(store: FakeDataStore) = AudioChainRepository(store)
    private fun json() = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Test
    fun `missing document yields defaults with chain and mute off`() = runTest {
        val state = repository(FakeDataStore()).state.first()
        assertNull(state.issue)
        assertTrue(state.writable)
        assertFalse(state.document.chainEnabled)
        assertFalse(state.document.muted)
        assertEquals(AudioChainPresetId.OFF.key, state.document.presetId)
    }

    @Test
    fun `updates persist a versioned document and round-trip presets and user presets`() = runTest {
        val store = FakeDataStore()
        val repo = repository(store)
        assertTrue(repo.setMuted(true))
        assertTrue(repo.selectPreset(AudioChainPresetId.OUTDOORS_WIND.key))
        assertTrue(
            repo.saveUserPreset(
                UserAudioPreset(
                    "u42",
                    "Hall",
                    AudioChainParameters(
                        gate = NoiseGateSettings(thresholdDb = -40f),
                    ),
                ),
            ),
        )
        val stored = repo.state.first()
        assertTrue(stored.document.muted)
        assertTrue(stored.document.chainEnabled)
        assertEquals("user:u42", stored.document.presetId)
        assertEquals(-40f, stored.document.parameters.gate.thresholdDb)
        assertEquals("Hall", stored.document.userPresets.single().name)
        val raw = store.raw()[AudioChainRepository.PrefsKey].orEmpty()
        val decoded = json().decodeFromString(AudioChainDocument.serializer(), raw)
        assertEquals(2, decoded.schemaVersion)

        assertTrue(repo.deleteUserPreset("u42"))
        val afterDelete = repo.state.first().document
        assertTrue(afterDelete.userPresets.isEmpty())
        assertEquals(AudioChainPresetId.QUIET_ROOM.key, afterDelete.presetId)
        assertTrue(afterDelete.chainEnabled)
    }

    @Test
    fun `corrupt json uses defaults and preserves the raw value until a user edit`() = runTest {
        val broken = "{not valid audio json"
        val store = FakeDataStore(preferencesOf(AudioChainRepository.PrefsKey to broken))
        val repo = repository(store)
        val state = repo.state.first()
        assertEquals(AudioChainIssue.CORRUPT, state.issue)
        assertTrue(state.writable)
        assertFalse(state.document.chainEnabled)
        assertEquals(broken, store.raw()[AudioChainRepository.PrefsKey])

        assertTrue(repo.setMuted(true))
        val repaired = repo.state.first()
        assertEquals(null, repaired.issue)
        assertTrue(repaired.document.muted)
        assertTrue(store.raw()[AudioChainRepository.PrefsKey]!!.contains("\"muted\":true"))
    }

    @Test
    fun `newer schema is never overwritten and reports a diagnostic`() = runTest {
        val future = """
            {"schemaVersion":9,"muted":true,"chainEnabled":true,"presetId":"FUTURE","parameters":{},"userPresets":[],"newField":true}
        """.trimIndent()
        val store = FakeDataStore(preferencesOf(AudioChainRepository.PrefsKey to future))
        val repo = repository(store)
        val state = repo.state.first()
        assertEquals(AudioChainIssue.FUTURE_SCHEMA, state.issue)
        assertFalse(state.writable)
        assertFalse(state.document.chainEnabled)
        assertFalse(state.document.muted)

        assertFalse(repo.setMuted(true))
        assertFalse(repo.selectPreset(AudioChainPresetId.QUIET_ROOM.key))
        assertEquals(future, store.raw()[AudioChainRepository.PrefsKey])
    }

    @Test
    fun `older schema versions are treated as corrupt instead of silently migrating`() = runTest {
        val old = """{"schemaVersion":0,"muted":false,"chainEnabled":true,"presetId":"QUIET_ROOM","parameters":{},"userPresets":[]}"""
        val store = FakeDataStore(preferencesOf(AudioChainRepository.PrefsKey to old))
        val state = repository(store).state.first()
        assertEquals(AudioChainIssue.CORRUPT, state.issue)
        assertFalse(state.document.chainEnabled)
        assertEquals(old, store.raw()[AudioChainRepository.PrefsKey])
    }

    @Test
    fun `schema one documents load with zero offset and persist schema two after a sync offset change`() = runTest {
        val v1 = """{"schemaVersion":1,"muted":false,"chainEnabled":true,"presetId":"QUIET_ROOM","parameters":{},"userPresets":[]}"""
        val store = FakeDataStore(preferencesOf(AudioChainRepository.PrefsKey to v1))
        val repo = repository(store)
        val loaded = repo.state.first()
        assertNull(loaded.issue)
        assertTrue(loaded.writable)
        assertEquals(0, loaded.document.syncOffsetMs)

        assertTrue(repo.setSyncOffset(150))
        val updated = repo.state.first()
        assertEquals(150, updated.document.syncOffsetMs)
        val stored = store.raw()[AudioChainRepository.PrefsKey].orEmpty()
        val decoded = json().decodeFromString(AudioChainDocument.serializer(), stored)
        assertEquals(2, decoded.schemaVersion)
        assertEquals(150, decoded.syncOffsetMs)
    }

    @Test
    fun `stored out-of-range values are normalized on read without writing`() = runTest {
        val raw = json().encodeToString(
            AudioChainDocument(
                chainEnabled = true,
                presetId = AudioChainPresetId.QUIET_ROOM.key,
                parameters = AudioChainParameters(gate = NoiseGateSettings(thresholdDb = 10f)),
            ),
        ).replace("\"thresholdDb\":10.0", "\"thresholdDb\":100.0")
        val store = FakeDataStore(preferencesOf(AudioChainRepository.PrefsKey to raw))
        val state = repository(store).state.first()
        assertEquals(0f, state.document.parameters.gate.thresholdDb)
        assertEquals(raw, store.raw()[AudioChainRepository.PrefsKey])
    }

    @Test
    fun `stored sync offset outside the range is clamped on read`() = runTest {
        val raw = json().encodeToString(AudioChainDocument(syncOffsetMs = 100))
            .replace("\"syncOffsetMs\":100", "\"syncOffsetMs\":9999")
        val store = FakeDataStore(preferencesOf(AudioChainRepository.PrefsKey to raw))
        val state = repository(store).state.first()
        assertEquals(AudioChainDocument.MAX_SYNC_OFFSET_MS, state.document.syncOffsetMs)
        assertEquals(raw, store.raw()[AudioChainRepository.PrefsKey])
    }
}
