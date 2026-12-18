package com.vivid.irlbroadcaster.remote

import com.vivid.core.data.SettingsRepository
import com.vivid.core.network.obs.OBSWebSocketClient
import com.vivid.core.network.obs.requests.CreateInput
import com.vivid.core.network.obs.requests.CreateScene
import com.vivid.core.network.obs.requests.GetInputList
import com.vivid.core.network.obs.requests.GetRecordStatus
import com.vivid.core.network.obs.requests.GetSceneList
import com.vivid.core.network.obs.requests.GetStreamStatus
import com.vivid.core.network.obs.requests.Request
import com.vivid.core.network.obs.requests.RequestType
import com.vivid.core.network.obs.requests.SetCurrentProgramScene
import com.vivid.core.network.obs.requests.SetInputAudioSyncOffset
import com.vivid.core.network.obs.requests.SetInputMute
import com.vivid.core.network.obs.requests.StartRecord
import com.vivid.core.network.obs.requests.StartStream
import com.vivid.core.network.obs.requests.StopRecord
import com.vivid.core.network.obs.requests.StopStream
import com.vivid.core.network.obs.requests.TakeSourceScreenshot
import com.vivid.core.remote.AgentFailure
import com.vivid.core.remote.AgentParameters
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class AgentObs @Inject constructor(
    private val client: OBSWebSocketClient,
    private val settings: SettingsRepository,
) {
    private var restoreScene: String? = null
    private var activeConnection: Connection? = null

    private class Connection(val id: String?, val host: String, val port: Int, val tls: Boolean, val password: String) {
        fun matches(id: String?, host: String, port: Int, tls: Boolean, password: String): Boolean =
            this.id == id && this.host == host && this.port == port && this.tls == tls && this.password == password
    }

    fun status(): JsonObject = buildJsonObject {
        put("connected", client.isConnected.value)
        put("scenes", JsonArray(client.scenes.value.map(::JsonPrimitive)))
        put("inputs", JsonArray(client.inputs.value.map(::JsonPrimitive)))
        put("programScene", client.currentProgramScene.value?.let(::JsonPrimitive) ?: JsonNull)
        put("muted", buildJsonObject { client.muteStates.value.forEach { (name, state) -> put(name, state) } })
        put(
            "syncOffsetsMillis",
            buildJsonObject {
                client.syncOffsets.value.forEach { (name, offsetNs) -> put(name, offsetNs / 1_000_000L) }
            },
        )
        put("streaming", client.outputs.value.streaming?.let(::JsonPrimitive) ?: JsonNull)
        put("recording", client.outputs.value.recording?.let(::JsonPrimitive) ?: JsonNull)
    }

    suspend fun connect(): JsonObject {
        val stored = settings.appSettingsFlow.first()
        if (!stored.obsRemoteEnabled) throw AgentFailure("OBS_DISABLED")
        val port = stored.obsPort.toIntOrNull()?.takeIf { it in 1..65_535 }
            ?: throw AgentFailure("INVALID_OBS_PORT", -32602)
        activeConnection = null
        client.connect(stored.obsPassword, stored.obsHost, port, stored.obsUseTls)
        restoreScene = null
        try {
            if (withTimeoutOrNull(5_000) { client.isConnected.first { it } } != true) {
                throw AgentFailure("OBS_CONNECTION_FAILED")
            }
            request(GetInputList(), RequestType.GetInputList)
            request(GetSceneList(), RequestType.GetSceneList)
            request(GetStreamStatus(), RequestType.GetStreamStatus)
            request(GetRecordStatus(), RequestType.GetRecordStatus)
            activeConnection = Connection(stored.activeStreamId, stored.obsHost, port, stored.obsUseTls, stored.obsPassword)
            return status()
        } finally {
            if (activeConnection == null) client.disconnect()
        }
    }

    fun disconnect(): JsonObject {
        client.disconnect()
        activeConnection = null
        restoreScene = null
        return status()
    }

    suspend fun command(name: String, params: AgentParameters): JsonObject {
        checkConnection()
        when (name) {
            "scene" -> {
                val scene = params.string("id")
                if (scene !in client.scenes.value) notFound()
                setScene(scene)
            }
            "mute" -> request(SetInputMute(input(params), params.boolean(ENABLED)), RequestType.SetInputMute)
            "sync" -> {
                val offset = params.int("milliseconds")
                require(offset in -950..20_000)
                request(SetInputAudioSyncOffset(input(params), offset), RequestType.SetInputAudioSyncOffset)
            }
            "stream" -> output(recording = false, enabled = params.boolean(ENABLED))
            "record" -> output(recording = true, enabled = params.boolean(ENABLED))
            "blackout" -> blackout(params.boolean(ENABLED))
            "screenshot" -> {
                val source = client.currentProgramScene.value ?: notFound()
                val frame = request(TakeSourceScreenshot(source, "png", 160, 90), RequestType.GetSourceScreenshot)
                val image = frame.image?.takeIf { it.length <= 128 * 1024 } ?: throw AgentFailure("OBS_IMAGE_UNAVAILABLE")
                return buildJsonObject { put("data", image) }
            }
        }
        return status()
    }

    private suspend fun checkConnection() {
        val stored = settings.appSettingsFlow.first()
        if (!stored.obsRemoteEnabled) throw AgentFailure("OBS_DISABLED")
        val port = stored.obsPort.toIntOrNull() ?: throw AgentFailure("INVALID_OBS_PORT", -32602)
        if (activeConnection?.matches(stored.activeStreamId, stored.obsHost, port, stored.obsUseTls, stored.obsPassword) != true ||
            !client.isConnected.value
        ) {
            throw AgentFailure("OBS_CONNECT_REQUIRED")
        }
    }

    private fun input(params: AgentParameters) = params.string("id").also {
        if (it !in client.inputs.value) notFound()
    }

    private suspend fun output(recording: Boolean, enabled: Boolean) {
        val previous = if (recording) {
            request(GetRecordStatus(), RequestType.GetRecordStatus)
        } else {
            request(GetStreamStatus(), RequestType.GetStreamStatus)
        }
        if (previous.active == enabled) return
        when {
            recording && enabled -> request(StartRecord(), RequestType.StartRecord)
            recording -> request(StopRecord(), RequestType.StopRecord)
            enabled -> request(StartStream(), RequestType.StartStream)
            else -> request(StopStream(), RequestType.StopStream)
        }
        if (recording) {
            request(GetRecordStatus(), RequestType.GetRecordStatus)
        } else {
            request(GetStreamStatus(), RequestType.GetStreamStatus)
        }
    }

    private suspend fun blackout(enabled: Boolean) {
        val current = client.currentProgramScene.value ?: notFound()
        if (enabled && current != BLACK_SCENE) {
            if (BLACK_SCENE !in client.scenes.value) {
                request(CreateScene(BLACK_SCENE), RequestType.CreateScene)
                request(
                    CreateInput(
                        BLACK_SCENE,
                        "Vivid Agent Black",
                        "color_source_v3",
                        mapOf("color" to 0xFF000000L),
                    ),
                    RequestType.CreateInput,
                )
            }
            setScene(BLACK_SCENE)
            restoreScene = current
        } else if (!enabled && current == BLACK_SCENE) {
            setScene(restoreScene ?: throw AgentFailure("OBS_RESTORE_SCENE_REQUIRED"))
            restoreScene = null
        }
    }

    private suspend fun setScene(scene: String) {
        request(SetCurrentProgramScene(scene), RequestType.SetCurrentProgramScene)
    }

    private suspend fun request(request: Request, type: RequestType): OBSWebSocketClient.ConfirmedReply {
        val response = client.confirm(request, type) ?: throw AgentFailure("OBS_NO_RESPONSE")
        if (!response.ok) throw AgentFailure("OBS_REQUEST_REJECTED")
        return response
    }

    private companion object {
        const val BLACK_SCENE = "Vivid Agent Blackout"
        const val ENABLED = "enabled"
    }
}
