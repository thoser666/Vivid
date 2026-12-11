package com.vivid.irlbroadcaster

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vivid.core.network.KtorClientFactory
import com.vivid.feature.settings.R as SettingsR
import com.vivid.feature.streaming.R as StreamingR
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Opt-in smoke test for pairing, permissions and persistence on a dedicated installation. */
@RunWith(AndroidJUnit4::class)
class AgentControlInstrumentedTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(EmulatorTestPermissions.rule()).around(compose)

    @Test
    fun pairingAndRevocationUseTheProductionRpcAndSettings() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("runAgentControl") == "true")
        compose.onNodeWithContentDescription(label(StreamingR.string.streaming_settings_content_desc)).performClick()
        click(SettingsR.string.cat_remote_title)
        click(SettingsR.string.agent_start)
        val readOnly = connection()
        try {
            rpcSession(readOnly) {
                assertEquals(1, rpc("capabilities.get").getValue("result").jsonObject.getValue("version").jsonPrimitive.content.toInt())
                assertEquals(JsonPrimitive("FORBIDDEN"), rpc("settings.update").getValue("error").jsonObject["message"])
            }
        } finally {
            click(SettingsR.string.agent_stop)
        }
        assertTrue("The revoked token cannot open a new session",
            runCatching { rpcSession(readOnly) { rpc("capabilities.get") } }.isFailure)

        click(SettingsR.string.agent_scope_configure)
        click(SettingsR.string.agent_start)
        val key = "localOverlays.showFps"
        try {
            val allowed = connection()
            rpcSession(allowed) {
                val before = rpc("settings.get").getValue("result").jsonObject
                val original = before.getValue("values").jsonObject.getValue(key).jsonPrimitive.boolean
                try {
                    val changed = update(key, !original, before.getValue("revision"))
                    assertEquals(JsonPrimitive(!original), changed.getValue("result").jsonObject
                        .getValue("values").jsonObject[key])
                    val stored = compose.activity.settingsRepository.appSettingsFlow.first()
                    assertEquals(!original, stored.localOverlays.showFps)
                    val stale = update(key, original, before.getValue("revision"))
                    assertEquals(JsonPrimitive("REVISION_CONFLICT"), stale.getValue("error").jsonObject["message"])
                } finally {
                    val stored = rpc("settings.get").getValue("result").jsonObject
                    update(key, original, stored.getValue("revision")).getValue("result")
                }
            }
        } finally {
            click(SettingsR.string.agent_stop)
        }
    }

    private fun click(id: Int) = compose.onNodeWithText(label(id)).performScrollTo().performClick()

    private fun label(id: Int) = compose.activity.getString(id)

    private fun connection(): Pair<Int, String> {
        val format = compose.activity.getString(SettingsR.string.agent_port, 0)
        val pattern = Regex(format.split("0").joinToString("(\\d+)") { Regex.escape(it) })
        compose.waitUntil(timeoutMillis = 10_000) { pairingValues(pattern) != null }
        return checkNotNull(pairingValues(pattern))
    }

    private fun pairingValues(portPattern: Regex): Pair<Int, String>? {
        val port = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }
            .firstNotNullOfOrNull { portPattern.matchEntire(it.text)?.groupValues?.get(1)?.toIntOrNull() }
            ?: return null
        val token = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText), useUnmergedTree = true)
            .fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }
            .firstOrNull { it.matches(Regex("[a-f0-9-]{72}")) }
            ?: return null
        return port to token
    }

    private fun rpcSession(endpoint: Pair<Int, String>, block: suspend DefaultClientWebSocketSession.() -> Unit) {
        val (port, token) = endpoint
        KtorClientFactory.create().use { client ->
            runBlocking {
                withTimeout(25_000) {
                    client.webSocket(urlString = "ws://127.0.0.1:$port/api/v1/ws", request = {
                        header("Authorization", "Bearer " + token)
                    }, block = block)
                }
            }
        }
    }

    private suspend fun DefaultClientWebSocketSession.update(
        key: String, value: Boolean, revision: kotlinx.serialization.json.JsonElement,
    ): JsonObject = rpc("settings.update", buildJsonObject {
        put("expectedRevision", revision)
        put("changes", buildJsonObject { put(key, value) })
    })

    private suspend fun DefaultClientWebSocketSession.rpc(
        method: String, params: JsonObject = JsonObject(emptyMap()),
    ): JsonObject {
        send(Frame.Text(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", method)
            put("params", params)
        }.toString()))
        return Json.parseToJsonElement((incoming.receive() as Frame.Text).readText()).jsonObject
    }
}
