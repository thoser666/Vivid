package com.vivid.irlbroadcaster.remote

import com.google.gson.Gson
import com.vivid.core.data.AppSettings
import com.vivid.core.data.SettingsRepository
import com.vivid.core.network.KtorClientFactory
import com.vivid.core.network.obs.OBSWebSocketClient
import com.vivid.core.network.obs.requests.RequestType
import com.vivid.core.remote.AgentFailure
import com.vivid.core.remote.AgentParameters
import com.vivid.core.remote.AgentPermission
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Base64

private const val FIXTURE_SCENE = "Vivid Agent Fixture"
private const val FIXTURE_INPUT = "Vivid Fixture Audio"
private const val PROGRAM_SCENE = "programScene"

class AgentObsTest {
    @Test
    fun connectsOnlyAfterReadingStateAndRejectsCommandsForChangedProfile() = runTest {
        val client = mockk<OBSWebSocketClient>()
        val connected = MutableStateFlow(false)
        val settings = MutableStateFlow(AppSettings(obsRemoteEnabled = true, obsPassword = "fixture", activeStreamId = "one"))
        val requests = mutableListOf<RequestType>()
        every { client.isConnected } returns connected
        every { client.scenes } returns MutableStateFlow(listOf("Live"))
        every { client.inputs } returns MutableStateFlow(listOf("Audio"))
        every { client.currentProgramScene } returns MutableStateFlow("Live")
        every { client.muteStates } returns MutableStateFlow(emptyMap())
        every { client.syncOffsets } returns MutableStateFlow(emptyMap())
        every { client.outputs } returns MutableStateFlow(OBSWebSocketClient.OutputStatus(false, false))
        every { client.connect("fixture", "localhost", 4455, false) } answers { connected.value = true }
        coEvery { client.confirm(any(), any()) } coAnswers {
            requests += secondArg<RequestType>()
            OBSWebSocketClient.ConfirmedReply(true, false, null)
        }
        val obs = AgentObs(client, repository(settings))
        assertEquals(JsonPrimitive("Live"), obs.connect()[PROGRAM_SCENE])
        assertEquals(
            listOf(
                RequestType.GetInputList,
                RequestType.GetSceneList,
                RequestType.GetStreamStatus,
                RequestType.GetRecordStatus,
            ),
            requests,
        )

        settings.value = settings.value.copy(activeStreamId = "two")
        val problem = runCatching { obs.command("scene", params("id" to JsonPrimitive("Live"))) }.exceptionOrNull()
        assertEquals("OBS_CONNECT_REQUIRED", (problem as AgentFailure).reason)
        assertFalse(RequestType.SetCurrentProgramScene in requests)
    }

    @Test(timeout = 45_000)
    fun controlsAnIsolatedObsFixtureWhenConfigured() {
        val port = System.getenv("VIVID_TEST_OBS_PORT")?.toIntOrNull()
        val password = System.getenv("VIVID_TEST_OBS_PASSWORD")
        assumeTrue("Requires an isolated OBS fixture", port != null && !password.isNullOrBlank())
        val http = KtorClientFactory.create()
        val client = OBSWebSocketClient(http, Gson())
        val obs = AgentObs(
            client,
            repository(
                MutableStateFlow(
                    AppSettings(
                        obsRemoteEnabled = true,
                        obsHost = "127.0.0.1",
                        obsPort = port.toString(),
                        obsPassword = password.orEmpty(),
                    ),
                ),
            ),
        )
        try {
            runBlocking {
                val state = obs.connect()
                assertTrue(JsonPrimitive(FIXTURE_SCENE) in state.getValue("scenes").jsonArray)
                assertTrue(JsonPrimitive(FIXTURE_INPUT) in state.getValue("inputs").jsonArray)
                assertEquals(JsonPrimitive(false), state["streaming"])
                assertEquals(JsonPrimitive(false), state["recording"])
                assertEquals(
                    JsonPrimitive(FIXTURE_SCENE),
                    obs.command(
                        "scene",
                        params("id" to JsonPrimitive(FIXTURE_SCENE)),
                    )[PROGRAM_SCENE],
                )
                val audio = "id" to JsonPrimitive(FIXTURE_INPUT)
                val enabled = "enabled" to JsonPrimitive(true)
                val disabled = "enabled" to JsonPrimitive(false)
                assertEquals(
                    JsonPrimitive(true),
                    obs.command("mute", params(audio, enabled))["muted"]!!
                        .jsonObject[FIXTURE_INPUT],
                )
                val sync = obs.command("sync", params(audio, "milliseconds" to JsonPrimitive(70)))
                assertEquals(JsonPrimitive(70), sync.getValue("syncOffsetsMillis").jsonObject[FIXTURE_INPUT])
                obs.command("mute", params(audio, disabled))

                assertEquals(JsonPrimitive("Vivid Agent Blackout"), obs.command("blackout", params(enabled))[PROGRAM_SCENE])
                assertEquals(JsonPrimitive(FIXTURE_SCENE), obs.command("blackout", params(disabled))[PROGRAM_SCENE])
                val data = obs.command("screenshot", params()).getValue("data") as JsonPrimitive
                val png = Base64.getDecoder().decode(data.content.substringAfter(','))
                assertEquals(listOf(80, 78, 71), png.slice(1..3).map(Byte::toInt))

                obs.command("record", params(enabled))
                withTimeout(6_000) { client.outputs.first { it.recording == true } }
                val recordings = System.getenv("VIVID_TEST_OBS_RECORDINGS")
                if (recordings != null) delay(3_000) // Capture a sample before finalizing the container.
                obs.command("record", params(disabled))
                withTimeout(6_000) { client.outputs.first { it.recording == false } }
                recordings?.let { directory ->
                    awaitMedia {
                        File(directory).listFiles().orEmpty().any {
                            it.extension in setOf("mkv", "mp4") && it.length() > 1024
                        }
                    }
                }
                if (System.getenv("VIVID_TEST_OBS_INGEST") == "local") {
                    obs.command("stream", params(enabled))
                    withTimeout(6_000) { client.outputs.first { it.streaming == true } }
                    val capture = File(requireNotNull(System.getenv("VIVID_TEST_OBS_CAPTURE")))
                    awaitMedia { capture.length() > 1024 }
                    obs.command("stream", params(disabled))
                    withTimeout(6_000) { client.outputs.first { it.streaming == false } }
                }
                assertEquals(JsonNull, obs.disconnect()[PROGRAM_SCENE])
            }
        } finally {
            client.disconnect()
            http.close()
        }
    }

    private suspend fun awaitMedia(received: () -> Boolean) {
        withTimeout(10_000) {
            while (!received()) delay(100)
        }
    }

    private fun repository(settings: MutableStateFlow<AppSettings>): SettingsRepository =
        mockk<SettingsRepository>().also { repository -> every { repository.appSettingsFlow } returns settings }

    private fun params(vararg fields: Pair<String, JsonPrimitive>) = AgentParameters(
        buildJsonObject { fields.forEach { (name, value) -> put(name, value) } },
        setOf(AgentPermission.OBS),
    )
}
