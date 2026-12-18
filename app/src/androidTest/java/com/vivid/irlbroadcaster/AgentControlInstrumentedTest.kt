package com.vivid.irlbroadcaster

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vivid.core.data.UiMode
import com.vivid.core.network.KtorClientFactory
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.UUID
import com.vivid.feature.settings.R as SettingsR
import com.vivid.feature.streaming.R as StreamingR

/** Opt-in smoke test for pairing, permissions and persistence on a dedicated installation. */
@RunWith(AndroidJUnit4::class)
class AgentControlInstrumentedTest {
    private companion object {
        const val RESULT = "result"
        const val MESSAGE = "message"
        const val ERROR = "error"
        const val REVISION = "revision"
        const val STREAM_STATE = "stream"
        const val STREAM_GET = "stream.get"
        const val PROFILES_LIST = "profiles.list"
        const val EXPECTED_REVISION = "expectedRevision"
        const val CHANGES = "changes"
        const val SCENES_LIST = "scenes.list"
        const val REPLAYS_LIST = "replays.list"
        const val STREAMING = "STREAMING"
        const val REPLAYS_SET_RECORDING = "replays.setRecording"
    }

    private val composeRule = createAndroidComposeRule<MainActivity>()
    private var originalUiMode: UiMode? = null

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(EmulatorTestPermissions.rule())
        .around(composeRule)

    @After
    fun restoreInterfaceMode() {
        originalUiMode?.let { mode ->
            runBlocking { composeRule.activity.settingsRepository.updateUiMode(mode) }
        }
    }

    @Test
    fun pairingAndRevocationUseTheProductionRpcAndSettings() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("runAgentControl") == "true")
        openAgentSettings()
        click(SettingsR.string.agent_start)
        val readOnly = connection()
        try {
            rpcSession(readOnly) {
                assertEquals(1, rpc("capabilities.get").getValue(RESULT).jsonObject.getValue("version").jsonPrimitive.content.toInt())
                assertEquals(JsonPrimitive("FORBIDDEN"), rpc("settings.update").getValue(ERROR).jsonObject[MESSAGE])
            }
        } finally {
            click(SettingsR.string.agent_stop)
        }
        assertTrue(
            "The revoked token cannot open a new session",
            runCatching { rpcSession(readOnly) { rpc("capabilities.get") } }.isFailure,
        )

        click(SettingsR.string.agent_scope_configure)
        click(SettingsR.string.agent_start)
        val key = "localOverlays.showFps"
        try {
            val allowed = connection()
            rpcSession(allowed) {
                val before = rpc("settings.get").getValue(RESULT).jsonObject
                val original = before.getValue("values").jsonObject.getValue(key).jsonPrimitive.boolean
                try {
                    val changed = update(key, !original, before.getValue(REVISION))
                    assertEquals(
                        JsonPrimitive(!original),
                        changed.getValue(RESULT).jsonObject
                            .getValue("values").jsonObject[key],
                    )
                    val stored = composeRule.activity.settingsRepository.appSettingsFlow.first()
                    assertEquals(!original, stored.localOverlays.showFps)
                    val stale = update(key, original, before.getValue(REVISION))
                    assertEquals(JsonPrimitive("REVISION_CONFLICT"), stale.getValue(ERROR).jsonObject[MESSAGE])
                } finally {
                    val stored = rpc("settings.get").getValue(RESULT).jsonObject
                    update(key, original, stored.getValue(REVISION)).getValue(RESULT)
                }
            }
        } finally {
            click(SettingsR.string.agent_stop)
        }
    }

    @Test
    fun liveControlsUseTheConfiguredLoopbackTargets() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("runAgentLive") == "true")
        val primaryPort = requireNotNull(args.getString("localRtmpPort")).toInt()
        val secondaryPort = requireNotNull(args.getString("localSecondaryRtmpPort")).toInt()
        require(primaryPort in 1024..65535 && secondaryPort in 1024..65535 && primaryPort != secondaryPort)
        openAgentSettings()
        click(SettingsR.string.agent_scope_configure)
        click(SettingsR.string.agent_scope_live)
        click(SettingsR.string.agent_scope_credentials)
        click(SettingsR.string.agent_start)
        val endpoint = connection()
        var inSettings = true
        var savedProfile: JsonElement? = null
        var profileId: JsonPrimitive? = null
        var sceneId: JsonPrimitive? = null
        var widgetId: JsonPrimitive? = null
        var replaysBefore: Set<JsonElement>? = null
        try {
            rpcSession(endpoint) {
                assertEquals(JsonPrimitive("IDLE"), result(STREAM_GET).jsonObject[STREAM_STATE])
                val before = result(PROFILES_LIST).jsonObject
                savedProfile = before.getValue("activeId")
                val profile = result(
                    "profiles.create",
                    buildJsonObject {
                        put(EXPECTED_REVISION, before.getValue(REVISION))
                        put(
                            CHANGES,
                            buildJsonObject {
                                put("name", "Agent loopback fixture")
                                put("streamUrl", "rtmp://127.0.0.1:$primaryPort/live")
                                put("secondaryStreamUrl", "rtmp://127.0.0.1:$secondaryPort/live")
                                put("streamKey", "agent-fixture")
                                put("secondaryStreamKey", "agent-fixture")
                                put("encoderPreset", "HD30")
                                put("videoCodecPreference", "H264")
                                put("videoBitrateKbps", 1_000)
                                put("keyframeIntervalSeconds", 1)
                                put("replayAudioMode", "VIDEO_ONLY")
                            },
                        )
                    },
                ).jsonObject
                profileId = profile.newId("profiles")
                val saved = profile.getValue("profiles").jsonArray.last().jsonObject
                assertEquals(JsonPrimitive(true), saved["streamKeySet"])
                assertTrue("Write-only stream keys appear in the API response", !saved.containsKey("streamKey"))
                result("profiles.select", edit(profile, requireNotNull(profileId)))

                val library = result(SCENES_LIST).jsonObject
                val widgetLibrary = result(
                    "widgets.save",
                    buildJsonObject {
                        put(EXPECTED_REVISION, library.getValue(REVISION))
                        put(
                            CHANGES,
                            buildJsonObject {
                                put("name", "Agent overlay fixture")
                                put("type", "TEXT")
                            },
                        )
                    },
                ).jsonObject
                widgetId = widgetLibrary.newId("widgets")
                val sceneLibrary = result(
                    "scenes.save",
                    buildJsonObject {
                        put(EXPECTED_REVISION, widgetLibrary.getValue(REVISION))
                        put(
                            CHANGES,
                            buildJsonObject {
                                put("name", "Agent scene fixture")
                                put(
                                    "widgets",
                                    buildJsonArray {
                                        add(buildJsonObject { put("widgetId", requireNotNull(widgetId)) })
                                    },
                                )
                            },
                        )
                    },
                ).jsonObject
                sceneId = sceneLibrary.newId("scenes")
            }

            val device = InstrumentationRegistry.getInstrumentation()
            device.runOnMainSync { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            device.runOnMainSync { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            inSettings = false

            rpcSession(endpoint) {
                val capture = rpc("source.select", buildJsonObject { put("kind", "SCREEN_CAPTURE") })
                assertEquals(JsonPrimitive("USER_ACTION_REQUIRED"), capture[ERROR]?.jsonObject?.get(MESSAGE))
                assertEquals(JsonPrimitive(true), result("stream.preflight").jsonObject["screenCaptureConsentRequired"])

                val activate = buildJsonObject { put("id", requireNotNull(sceneId)) }
                assertEquals(sceneId, result("scenes.activate", activate).jsonObject["activeId"])
                val preflight = result("stream.preflight").jsonObject
                assertEquals(JsonPrimitive(true), preflight["foreground"])
                assertTrue(preflight.getValue("permissions").jsonArray.isEmpty())
                assertTrue(
                    preflight.getValue("issues").jsonArray.none {
                        it.jsonObject["severity"] == JsonPrimitive("ERROR")
                    },
                )
                val before = result(REPLAYS_LIST).jsonArray.mapTo(mutableSetOf()) {
                    it.jsonObject.getValue("id")
                }
                replaysBefore = before
                result("stream.start", operation())
                val streaming = waitForStream(STREAMING, targetCount = 2)
                assertTrue(
                    streaming.getValue("targets").jsonArray.all {
                        it.jsonObject["status"] == JsonPrimitive(STREAMING)
                    },
                )
                val filter = result("camera.setFilter", buildJsonObject { put("value", "GRAYSCALE") })
                assertEquals(JsonPrimitive("GRAYSCALE"), filter.jsonObject["filter"])
                assertEquals(
                    JsonPrimitive(true),
                    result(REPLAYS_SET_RECORDING, operation(enabled = true))
                        .jsonObject["recording"],
                )
                val clip = waitForReplayData(before)
                result(REPLAYS_SET_RECORDING, operation(enabled = false))
                result("replays.delete", buildJsonObject { put("id", clip.getValue("id")) })
                result("camera.setFilter", buildJsonObject { put("value", "NONE") })
                result("stream.stop", operation())
            }
            // A separate upgrade sees the final state using the same grant.
            rpcSession(endpoint) { waitForStream("IDLE") }
        } finally {
            try {
                rpcSession(endpoint) {
                    if (result(STREAM_GET).jsonObject["recording"] == JsonPrimitive(true)) {
                        result(REPLAYS_SET_RECORDING, operation(enabled = false))
                    }
                    replaysBefore?.let { existing ->
                        result(REPLAYS_LIST).jsonArray.map { it.jsonObject.getValue("id") }
                            .filterNot { it in existing }.forEach { id ->
                                result("replays.delete", buildJsonObject { put("id", id) })
                            }
                    }
                    result("stream.stop", operation())
                    waitForStream("IDLE")
                    sceneId?.let { result("scenes.delete", edit(result(SCENES_LIST).jsonObject, it)) }
                    widgetId?.let { result("widgets.delete", edit(result(SCENES_LIST).jsonObject, it)) }
                    savedProfile?.let { result("profiles.select", edit(result(PROFILES_LIST).jsonObject, it)) }
                    profileId?.let { result("profiles.delete", edit(result(PROFILES_LIST).jsonObject, it)) }
                }
            } finally {
                if (!inSettings) openAgentSettings()
                click(SettingsR.string.agent_stop)
            }
        }
    }

    private fun openAgentSettings() {
        composeRule.onNodeWithContentDescription(label(StreamingR.string.streaming_settings_content_desc))
            .performSemanticsAction(SemanticsActions.OnClick) { it.invoke() }
        val mode = runBlocking { composeRule.activity.settingsRepository.appSettingsFlow.first().uiMode }
        if (mode != UiMode.STUDIO) {
            originalUiMode = mode
            composeRule.onNodeWithTag("ui_mode_studio").performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick) { it.invoke() }
        }
        val category = label(SettingsR.string.cat_remote_title)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(category).fetchSemanticsNodes().isNotEmpty()
        }
        click(SettingsR.string.cat_remote_title)
    }

    private fun JsonObject.newId(list: String): JsonPrimitive =
        getValue(list).jsonArray.last().jsonObject.getValue("id").jsonPrimitive

    private fun edit(resource: JsonObject, id: JsonElement) = buildJsonObject {
        put(EXPECTED_REVISION, resource.getValue(REVISION))
        put("id", id)
    }

    private fun operation(enabled: Boolean? = null) = buildJsonObject {
        put("operationId", UUID.randomUUID().toString())
        if (enabled != null) put("enabled", enabled)
    }

    private suspend fun DefaultClientWebSocketSession.waitForStream(
        expected: String,
        targetCount: Int? = null,
    ): JsonObject = withTimeout(60_000) {
        var state = result(STREAM_GET).jsonObject
        while (state[STREAM_STATE] != JsonPrimitive(expected) ||
            targetCount != null && state.getValue("targets").jsonArray.count {
                it.jsonObject["status"] == JsonPrimitive(STREAMING)
            } != targetCount
        ) {
            check(expected == "IDLE" || state[STREAM_STATE] != JsonPrimitive("FAILED")) { "Streaming failed: $state" }
            delay(300)
            state = result(STREAM_GET).jsonObject
        }
        state
    }

    private suspend fun DefaultClientWebSocketSession.result(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
    ): JsonElement {
        val response = rpc(method, params)
        return checkNotNull(response[RESULT]) { "$method failed: ${response[ERROR]}" }
    }

    private suspend fun DefaultClientWebSocketSession.waitForReplayData(
        existingIds: Set<JsonElement>,
    ): JsonObject = withTimeout(15_000) {
        var clip: JsonObject?
        do {
            clip = result(REPLAYS_LIST).jsonArray.map { it.jsonObject }.firstOrNull {
                it.getValue("id") !in existingIds && it.getValue("bytes").jsonPrimitive.content.toLong() > 0L
            }
            if (clip == null) delay(250)
        } while (clip == null)
        clip
    }

    private fun click(id: Int) = composeRule.onNodeWithText(label(id)).performScrollTo()
        .performSemanticsAction(SemanticsActions.OnClick) { it.invoke() }

    private fun label(id: Int) = composeRule.activity.getString(id)

    private fun connection(): Pair<Int, String> {
        val format = composeRule.activity.getString(SettingsR.string.agent_port, 0)
        val pattern = Regex(format.split("0").joinToString("(\\d+)") { Regex.escape(it) })
        composeRule.waitUntil(timeoutMillis = 10_000) { pairingValues(pattern) != null }
        return checkNotNull(pairingValues(pattern))
    }

    private fun pairingValues(portPattern: Regex): Pair<Int, String>? {
        val port = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }
            .firstNotNullOfOrNull { portPattern.matchEntire(it.text)?.groupValues?.get(1)?.toIntOrNull() }
            ?: return null
        val token = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText), useUnmergedTree = true)
            .fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }
            .firstOrNull { it.matches(Regex("[a-f0-9-]{72}")) }
            ?: return null
        return port to token
    }

    private fun rpcSession(endpoint: Pair<Int, String>, block: suspend DefaultClientWebSocketSession.() -> Unit) {
        val (port, token) = endpoint
        KtorClientFactory.create().use { client ->
            runBlocking {
                withTimeout(100_000) {
                    client.webSocket(urlString = "ws://127.0.0.1:$port/api/v1/ws", request = {
                        header("Authorization", "Bearer " + token)
                    }, block = block)
                }
            }
        }
    }

    private suspend fun DefaultClientWebSocketSession.update(
        key: String,
        value: Boolean,
        revision: kotlinx.serialization.json.JsonElement,
    ): JsonObject = rpc(
        "settings.update",
        buildJsonObject {
            put(EXPECTED_REVISION, revision)
            put(CHANGES, buildJsonObject { put(key, value) })
        },
    )

    private suspend fun DefaultClientWebSocketSession.rpc(
        method: String,
        params: JsonObject = JsonObject(emptyMap()),
    ): JsonObject {
        send(
            Frame.Text(
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("method", method)
                    put("params", params)
                }.toString(),
            ),
        )
        return Json.parseToJsonElement((incoming.receive() as Frame.Text).readText()).jsonObject
    }
}
