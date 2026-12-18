package com.vivid.core.data

import com.vivid.core.remote.AgentFailure
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val CHAT_OVERLAY_ENABLED = "chatOverlayEnabled"
private const val VALUES = "values"

class AgentConfigurationTest {
    @Test
    fun settingsValidateAndCommitTogetherWithoutOverwritingAnInterveningUiEdit() = runTest {
        val repository = SettingsRepository(InMemoryPreferencesDataStore())
        val initial = repository.agentSettings(false).first()
        val invalid = buildJsonObject {
            put(CHAT_OVERLAY_ENABLED, true)
            put("imageWidgetOpacity", 2)
        }
        failsWith<IllegalArgumentException> { repository.editAgentSettings(revision(initial), invalid, false, false) }
        assertFalse(repository.appSettingsFlow.first().chatOverlayEnabled)

        repository.updateThemeSettings(ThemeMode.DARK, AccentColor.VIVID_GREEN)
        val change = buildJsonObject {
            put(CHAT_OVERLAY_ENABLED, true)
            put("cameraControls.mirrorFrontCamera", true)
        }
        assertEquals(
            "REVISION_CONFLICT",
            failsWith<AgentFailure> {
                repository.editAgentSettings(revision(initial), change, false, false)
            }.reason,
        )
        val fresh = revision(repository.agentSettings(false).first())
        val updated = repository.editAgentSettings(fresh, change, false, false)
        assertEquals(JsonPrimitive(true), updated[VALUES]!!.jsonObject[CHAT_OVERLAY_ENABLED])
        assertFalse("sentryEnabled" in updated[VALUES]!!.jsonObject)
        val actual = repository.appSettingsFlow.first()
        assertTrue(actual.cameraControls.mirrorFrontCamera)
        assertEquals(ThemeMode.DARK, actual.themeMode)
    }

    @Test
    fun credentialValuesAreWriteOnlyAndCannotBeReusedAtADifferentHost() = runTest {
        val repository = SettingsRepository(InMemoryPreferencesDataStore())
        val initial = revision(repository.agentSettings(true).first())
        val key = buildJsonObject { put("chatBotApiKey", "fixture-password-pattern") }
        assertEquals(
            "FORBIDDEN",
            failsWith<AgentFailure> {
                repository.editAgentSettings(initial, key, false, true)
            }.reason,
        )
        val result = repository.editAgentSettings(initial, key, true, true)
        assertFalse("fixture-password-pattern" in result.toString())
        assertEquals(JsonPrimitive(true), result[VALUES]!!.jsonObject["chatBotApiKey"])
        val host = buildJsonObject { put("chatBotApiBaseUrl", "https://localhost/v1") }
        assertEquals(
            "CREDENTIAL_REPLACEMENT_REQUIRED",
            failsWith<AgentFailure> {
                repository.editAgentSettings(revision(result), host, true, true)
            }.reason,
        )
        assertEquals("https://api.openai.com", repository.appSettingsFlow.first().chatBotApiBaseUrl)
    }

    @Test
    fun profileEditsPreserveLegacyMigrationAndRejectStaleSelections() = runTest {
        val repository = SettingsRepository(InMemoryPreferencesDataStore())
        repository.updateStreamSettings("rtmp://example.org/live", "fixture-password")
        val old = repository.profileSnapshots.first()
        assertEquals("legacy", old.activeId)
        val updated = repository.mutateStreamProfiles(old.revision) {
            it.profiles.map { profile -> profile.copy(name = "Studio") } to it.activeId
        }
        assertEquals("fixture-password", repository.appSettingsFlow.first().streamKey)
        assertEquals("Studio", updated.profiles.single().name)
        failsWith<AgentFailure> { repository.mutateStreamProfiles(old.revision) { it.profiles to null } }
        assertEquals("legacy", repository.profileSnapshots.first().activeId)
    }

    private fun revision(value: JsonObject): String = value.getValue("revision").jsonPrimitive.content

    private inline fun <reified T : Exception> failsWith(block: () -> Unit): T =
        assertInstanceOf(T::class.java, runCatching(block).exceptionOrNull())
}
