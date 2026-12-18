package com.vivid.irlbroadcaster.remote

import com.vivid.BuildConfig
import com.vivid.core.data.AgentSettingsFields
import com.vivid.core.data.PrivacyZone
import com.vivid.core.data.SceneRepository
import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.ZoneRepository
import com.vivid.core.log.LogStore
import com.vivid.core.log.displayName
import com.vivid.core.network.obs.OBSWebSocketClient
import com.vivid.core.remote.AgentFailure
import com.vivid.core.remote.AgentMethod
import com.vivid.core.remote.AgentOperations
import com.vivid.core.remote.AgentParameters
import com.vivid.core.remote.AgentPermission
import com.vivid.core.remote.AgentPermission.CONFIGURE
import com.vivid.core.remote.AgentPermission.CREDENTIALS
import com.vivid.core.remote.AgentPermission.DIAGNOSTICS
import com.vivid.core.remote.AgentPermission.LIVE
import com.vivid.core.remote.AgentPermission.OBS
import com.vivid.core.remote.AgentPermission.READ
import com.vivid.core.remote.StreamControl
import com.vivid.core.update.UpdateCheckResult
import com.vivid.core.update.UpdateChecker
import com.vivid.feature.chat.model.ChatAlertType
import com.vivid.feature.chat.twitch.TwitchChannelClient
import com.vivid.feature.chat.twitch.TwitchChatEventSubReader
import com.vivid.feature.chat.twitch.TwitchTokenStore
import com.vivid.feature.chat.twitch.twitchChannelConfig
import com.vivid.feature.streaming.StreamingEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class VividAgentOperations @Inject constructor(
    private val settings: SettingsRepository,
    private val sceneRepository: SceneRepository,
    private val zones: ZoneRepository,
    private val stream: StreamControl,
    private val engine: StreamingEngine,
    private val obsClient: OBSWebSocketClient,
    private val profiles: AgentProfiles,
    private val scenes: AgentScenes,
    private val live: AgentLive,
    private val obs: AgentObs,
    private val media: AgentMedia,
    private val logs: LogStore,
    private val updates: UpdateChecker,
    private val twitch: TwitchChannelClient,
    private val twitchTokenStore: TwitchTokenStore,
    private val chat: TwitchChatEventSubReader,
) : AgentOperations {
    private val hasTelemetry = !BuildConfig.FOSS_BUILD
    private val publicSettings = settings.agentSettings(hasTelemetry)

    override fun state(permissions: Set<AgentPermission>): Flow<JsonObject> {
        if (READ !in permissions) return flowOf(JsonObject(emptyMap()))
        val settingState = combine(
            publicSettings,
            settings.profileSnapshots,
            sceneRepository.librarySnapshots,
            zones.configuration,
        ) { settings, profiles, library, privacy ->
            buildJsonObject {
                put("settingsRevision", settings.getValue(REVISION))
                put("profilesRevision", profiles.revision)
                put("libraryRevision", library.revision)
                put("privacyRevision", privacy.revision)
            }
        }
        val liveState = combine(stream.status, engine.activeSourceKind, engine.targetStates, engine.replayState) { _, _, _, _ ->
            live.status()
        }
        val obsState = if (OBS in permissions) {
            val obsSources = combine(
                obsClient.isConnected,
                obsClient.scenes,
                obsClient.inputs,
                obsClient.currentProgramScene,
                obsClient.muteStates,
            ) { _, _, _, _, _ -> Unit }
            combine(obsSources, obsClient.outputs, obsClient.syncOffsets) { _, _, _ -> obs.status() }
        } else {
            flowOf(JsonObject(emptyMap()))
        }
        return combine(settingState, liveState, obsState) { config, live, obs ->
            buildJsonObject {
                put("configuration", config)
                put("live", live)
                if (OBS in permissions) put("obs", obs)
            }
        }.distinctUntilChanged()
    }

    override val methods: Map<String, AgentMethod> = buildMap {
        put("state.get", rpc(READ) { state(it.permissions).first() })
        put(
            "app.info",
            rpc(READ) {
                buildJsonObject {
                    put("version", BuildConfig.VERSION_NAME)
                    put("flavor", BuildConfig.FLAVOR)
                    put("telemetryAvailable", hasTelemetry)
                }
            },
        )
        put(
            "updates.check",
            rpc(READ) {
                when (val result = updates.check(BuildConfig.VERSION_NAME)) {
                    is UpdateCheckResult.UpToDate -> buildJsonObject {
                        put("available", false)
                        put("latestVersion", result.latestVersion)
                    }
                    is UpdateCheckResult.UpdateAvailable -> buildJsonObject {
                        put("available", true)
                        put("latestVersion", result.latestVersion)
                        put("releaseUrl", result.releaseUrl)
                    }
                    is UpdateCheckResult.Error -> throw AgentFailure("UPDATE_CHECK_FAILED")
                }
            },
        )
        put("settings.get", rpc(READ) { publicSettings.first() })
        put(
            "settings.update",
            rpc(CONFIGURE, EXPECTED_REVISION to revision, CHANGES to AgentSettingsFields.schema(hasTelemetry)) {
                settings.editAgentSettings(it.string(EXPECTED_REVISION), it.obj(CHANGES), CREDENTIALS in it.permissions, hasTelemetry)
            },
        )
        put("profiles.list", rpc(READ) { profiles.view(settings.profileSnapshots.first()) })
        put(
            "profiles.create",
            rpc(CONFIGURE, EXPECTED_REVISION to revision, CHANGES to AgentProfiles.schema) {
                profiles.change("create", it)
            },
        )
        put(
            "profiles.update",
            rpc(CONFIGURE, "id" to string, EXPECTED_REVISION to revision, CHANGES to AgentProfiles.schema) {
                profiles.change("update", it)
            },
        )
        put(
            "profiles.select",
            rpc(CONFIGURE, "id" to JsonPrimitive("string|null"), EXPECTED_REVISION to revision) {
                profiles.change("select", it)
            },
        )
        put("profiles.delete", rpc(CONFIGURE, "id" to string, EXPECTED_REVISION to revision) { profiles.change("delete", it) })
        put("profiles.reorder", rpc(CONFIGURE, "ids" to strings, EXPECTED_REVISION to revision) { profiles.change("reorder", it) })

        put("scenes.list", rpc(READ) { scenes.get() })
        put("widgets.list", rpc(READ) { scenes.get() })
        for (group in listOf("scenes", "widgets")) {
            val extras = if (group == "widgets") arrayOf("visibility" to obj) else emptyArray()
            put(
                group + ".save",
                rpc(
                    CONFIGURE,
                    "id" to string,
                    EXPECTED_REVISION to revision,
                    CHANGES to obj,
                    *extras,
                    optional = setOf("id", "visibility"),
                ) {
                    scenes.change(group, "save", it)
                },
            )
            put(group + ".delete", rpc(CONFIGURE, "id" to string, EXPECTED_REVISION to revision) { scenes.change(group, "delete", it) })
            put(group + ".reorder", rpc(CONFIGURE, "ids" to strings, EXPECTED_REVISION to revision) { scenes.change(group, "reorder", it) })
        }
        put("scenes.activate", rpc(LIVE, "id" to string) { live.activate(it.string("id")) })
        put("scenes.setAutoSwitch", rpc(LIVE, ENABLED to bool, "intervalSeconds" to number) { live.autoSwitch(it) })

        put(
            "assets.begin",
            rpc(CONFIGURE, "bytes" to number, "mimeType" to string) {
                buildJsonObject { put("id", media.begin(it.long("bytes"), it.string("mimeType"))) }
            },
        )
        put(
            "assets.append",
            rpc(CONFIGURE, "id" to string, OFFSET to number, "base64" to string) {
                buildJsonObject { put(OFFSET, media.append(it.string("id"), it.long(OFFSET), it.string("base64"))) }
            },
        )
        put(
            "assets.commit",
            rpc(CONFIGURE, "id" to string) {
                media.commit(it.string("id"))
                AgentLive.accepted()
            },
        )
        put("privacy.get", rpc(READ) { privacyView(zones.configuration.first()) })
        put(
            "privacy.update",
            rpc(CONFIGURE, EXPECTED_REVISION to revision, CHANGES to obj) {
                val changes = it.obj(CHANGES)
                require(changes.isNotEmpty() && changes.keys.all { key -> key in privacyFields })
                val values = AgentParameters(changes, it.permissions)
                val current = zones.configure(it.string(EXPECTED_REVISION)) { previous ->
                    previous.copy(
                        enabled = if (ENABLED in changes) values.boolean(ENABLED) else previous.enabled,
                        faceBlur = if (FACE_BLUR in changes) values.boolean(FACE_BLUR) else previous.faceBlur,
                        fullFrameBlur = if (FULL_FRAME_BLUR in changes) values.boolean(FULL_FRAME_BLUR) else previous.fullFrameBlur,
                        environmentBlur = if (ENVIRONMENT_BLUR in changes) values.boolean(ENVIRONMENT_BLUR) else previous.environmentBlur,
                        zones = if (ZONES in changes) Json.decodeFromJsonElement(zoneList, values.array(ZONES)) else previous.zones,
                    )
                }
                withContext(Dispatchers.Main.immediate) {
                    engine.setPrivacyZones(current.zones)
                    engine.setPrivacyEnabled(current.enabled)
                    engine.setFaceBlurEnabled(current.faceBlur)
                    engine.setFullFramePrivacy(current.fullFrameBlur)
                    engine.setEnvironmentBlur(current.environmentBlur)
                }
                privacyView(current)
            },
        )

        put("stream.get", rpc(READ) { live.status() })
        put("preview.capture", rpc(AgentPermission.PREVIEW) { live.preview() })
        put("stream.preflight", rpc(READ) { live.preflight() })
        put(
            "stream.start",
            rpc(LIVE, OPERATION_ID to string) {
                it.string(OPERATION_ID)
                live.start()
            },
        )
        put(
            "stream.stop",
            rpc(LIVE, OPERATION_ID to string) {
                it.string(OPERATION_ID)
                live.stop()
            },
        )
        put(
            "source.select",
            rpc(
                LIVE,
                "kind" to string,
                "id" to string,
                "assetId" to string,
                optional = setOf("id", "assetId"),
            ) { live.source(it) },
        )
        put("replays.list", rpc(READ) { live.replays() })
        put(
            "replays.setRecording",
            rpc(LIVE, ENABLED to bool, OPERATION_ID to string) {
                it.string(OPERATION_ID)
                live.replaySetting(it.boolean(ENABLED))
            },
        )
        put("replays.delete", rpc(LIVE, "id" to string) { live.deleteReplay(it.string("id")) })
        for (action in listOf("start", "pause", "skip", "reset")) {
            put("pomodoro." + action, rpc(LIVE, "id" to string) { live.pomodoro(action, it.string("id")) })
        }

        put("camera.get", rpc(READ) { live.cameraState() })
        put("camera.setZoom", rpc(LIVE, VALUE to number) { live.camera("zoom", it) })
        put("camera.setTorch", rpc(LIVE, ENABLED to bool) { live.camera("torch", it) })
        put("camera.setFocusDistance", rpc(LIVE, "diopters" to number) { live.camera("focus", it) })
        put("camera.setFocusMode", rpc(LIVE, VALUE to string) { live.camera("focusMode", it) })
        put("camera.focusAt", rpc(LIVE, "x" to number, "y" to number) { live.camera("focusAt", it) })
        put("camera.setLowLightBoost", rpc(LIVE, ENABLED to bool) { live.camera("lowLight", it) })
        put("camera.selectLens", rpc(LIVE, "id" to string) { live.camera("lens", it) })
        put("camera.setExposure", rpc(LIVE, VALUE to number) { live.camera("exposure", it) })
        put("camera.setAutoExposure", rpc(LIVE, ENABLED to bool) { live.camera("autoExposure", it) })
        put("camera.setAutoWhiteBalance", rpc(LIVE, ENABLED to bool) { live.camera("autoWhiteBalance", it) })
        put("camera.setFilter", rpc(LIVE, VALUE to string) { live.camera("filter", it) })
        put("camera.setLut", rpc(LIVE, VALUE to string) { live.camera("lut", it) })
        put("camera.setColorSpace", rpc(LIVE, VALUE to string) { live.camera("colorSpace", it) })

        put("obs.get", rpc(OBS) { obs.status() })
        put("obs.connect", rpc(OBS) { obs.connect() })
        put("obs.disconnect", rpc(OBS) { obs.disconnect() })
        put("obs.setScene", rpc(OBS, "id" to string) { obs.command("scene", it) })
        put("obs.setMute", rpc(OBS, "id" to string, ENABLED to bool) { obs.command("mute", it) })
        put("obs.setSyncOffset", rpc(OBS, "id" to string, "milliseconds" to number) { obs.command("sync", it) })
        put("obs.setStreaming", rpc(OBS, ENABLED to bool) { obs.command("stream", it) })
        put("obs.setRecording", rpc(OBS, ENABLED to bool) { obs.command("record", it) })
        put("obs.setBlackout", rpc(OBS, ENABLED to bool) { obs.command("blackout", it) })
        put(
            "obs.screenshot",
            rpc(OBS, OPERATION_ID to string) {
                it.string(OPERATION_ID)
                obs.command("screenshot", it)
            },
        )

        put(
            "chat.testAlert",
            rpc(LIVE, "type" to string) {
                if (!chat.triggerSharedTestAlert(enumValueOf<ChatAlertType>(it.string("type")))) throw AgentFailure("BUSY")
                AgentLive.accepted()
            },
        )
        put(
            "twitch.applyChannelSettings",
            rpc(LIVE) {
                val selected = settings.appSettingsFlow.first()
                val config = selected.twitchChannelConfig(twitchTokenStore)
                if (!config.isConfigured) throw AgentFailure("USER_ACTION_REQUIRED")
                twitch.updateChannelInfo(config, selected.twitchStreamTitle, selected.twitchStreamCategory)
                AgentLive.accepted()
            },
        )

        put(
            "logs.list",
            rpc(DIAGNOSTICS, "days" to number, "limit" to number) {
                val days = it.int("days")
                val limit = it.int("limit")
                require(days in 1..30 && limit in 1..30)
                withContext(Dispatchers.IO) {
                    JsonArray(
                        logs.load(days).takeLast(limit).map { entry ->
                            buildJsonObject {
                                put("timestampMillis", entry.timestampMillis)
                                put("level", entry.level.displayName())
                                put("tag", entry.tag.take(160))
                                put("message", entry.message.take(4096))
                                put("isCrash", entry.isCrash)
                            }
                        },
                    )
                }
            },
        )
    }

    private fun privacyView(value: ZoneRepository.Configuration) = buildJsonObject {
        put(REVISION, value.revision)
        put(ENABLED, value.enabled)
        put(FACE_BLUR, value.faceBlur)
        put(FULL_FRAME_BLUR, value.fullFrameBlur)
        put(ENVIRONMENT_BLUR, value.environmentBlur)
        put(ZONES, Json.encodeToJsonElement(zoneList, value.zones))
    }

    private companion object {
        const val CHANGES = "changes"
        const val ENABLED = "enabled"
        const val ENVIRONMENT_BLUR = "environmentBlur"
        const val EXPECTED_REVISION = "expectedRevision"
        const val FACE_BLUR = "faceBlur"
        const val FULL_FRAME_BLUR = "fullFrameBlur"
        const val OFFSET = "offset"
        const val OPERATION_ID = "operationId"
        const val REVISION = "revision"
        const val VALUE = "value"
        const val ZONES = "zones"
        val string = JsonPrimitive("string")
        val revision = JsonPrimitive(REVISION)
        val strings = JsonPrimitive("string[]")
        val number = JsonPrimitive("number")
        val bool = JsonPrimitive("boolean")
        val obj = JsonPrimitive("object")
        val zoneList = ListSerializer(PrivacyZone.serializer())
        val privacyFields = setOf(ENABLED, FACE_BLUR, FULL_FRAME_BLUR, ENVIRONMENT_BLUR, ZONES)

        fun rpc(
            permission: AgentPermission,
            vararg params: Pair<String, JsonElement>,
            optional: Set<String> = emptySet(),
            action: suspend (AgentParameters) -> JsonElement,
        ): AgentMethod {
            val fields = params.toMap()
            return AgentMethod(permission, JsonObject(fields), optional) { input ->
                require(input.values.keys.all { it in fields || it == OPERATION_ID })
                action(input)
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal fun interface VividAgentModule {
    @Binds
    fun agentOperations(implementation: VividAgentOperations): AgentOperations
}
