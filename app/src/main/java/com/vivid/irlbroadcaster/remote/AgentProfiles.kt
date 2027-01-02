package com.vivid.irlbroadcaster.remote

import com.vivid.core.data.SettingsRepository
import com.vivid.core.data.StreamProfile
import com.vivid.core.data.agentEndpointOrigin
import com.vivid.core.remote.AgentFailure
import com.vivid.core.remote.AgentParameters
import com.vivid.core.remote.AgentPermission
import com.vivid.feature.streaming.ConfigIssueSeverity
import com.vivid.feature.streaming.StreamConfigValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import javax.inject.Inject

internal class AgentProfiles @Inject constructor(private val repository: SettingsRepository) {
    fun view(snapshot: SettingsRepository.ProfileSnapshot): JsonObject = buildJsonObject {
        put("revision", snapshot.revision)
        put("activeId", snapshot.activeId?.let(::JsonPrimitive) ?: JsonNull)
        put("profiles", JsonArray(snapshot.profiles.map(::publicProfile)))
    }

    suspend fun change(action: String, params: AgentParameters): JsonObject {
        val committed = repository.mutateStreamProfiles(params.string("expectedRevision")) { current ->
            val profiles = current.profiles
            val active = current.activeId
            when (action) {
                "create" -> {
                    require(profiles.size < 64)
                    val base = StreamProfile(id = UUID.randomUUID().toString(), name = "")
                    (profiles + updated(base, params)) to active
                }
                "update" -> {
                    val profile = profiles.find { it.id == params.string("id") } ?: notFound()
                    val updated = updated(profile, params)
                    profiles.map { if (it.id == updated.id) updated else it } to active
                }
                "delete" -> {
                    val id = params.string("id")
                    if (profiles.none { it.id == id }) notFound()
                    profiles.filterNot { it.id == id } to active.takeUnless { it == id }
                }
                "select" -> {
                    val id = params.nullableString("id")
                    if (id != null && profiles.none { it.id == id }) notFound()
                    profiles to id
                }
                "reorder" -> {
                    val ids = params.stringList("ids")
                    val indexed = profiles.associateBy { it.id }
                    require(ids.size == indexed.size && ids.toSet() == indexed.keys)
                    ids.map(indexed::getValue) to active
                }
                else -> error("Unknown profile operation")
            }
        }
        return JsonObject(view(committed) + ("effective" to JsonPrimitive("nextStart")))
    }

    private fun updated(base: StreamProfile, params: AgentParameters): StreamProfile {
        val changes = params.obj("changes")
        require(changes.isNotEmpty() && changes.keys.all { it in MUTABLE_FIELDS })
        if (changes.keys.any { it in CREDENTIAL_FIELDS }) params.requirePermission(AgentPermission.CREDENTIALS)
        val existing = encode(base)
        checkDestination(existing, changes, base.streamKey, "streamKey", STREAM_URL, "streamUseTls")
        checkDestination(existing, changes, base.secondaryStreamKey, "secondaryStreamKey", SECONDARY_STREAM_URL, "secondaryStreamUseTls")
        checkDestination(existing, changes, base.obsPassword, "obsPassword", OBS_HOST, "obsPort", "obsUseTls")
        val updated = json.decodeFromJsonElement(StreamProfile.serializer(), JsonObject(existing + changes))
        val sanitized = updated.copy(
            name = updated.name.trim(),
            streamUrl = updated.streamUrl.trim(),
            secondaryStreamUrl = updated.secondaryStreamUrl.trim(),
            obsHost = updated.obsHost.trim(),
            obsPort = updated.obsPort.trim(),
        )
        validate(sanitized)
        return sanitized
    }

    private fun publicProfile(profile: StreamProfile): JsonObject = buildJsonObject {
        val fields = encode(profile)
        for (name in PUBLIC_FIELDS) {
            when (name) {
                STREAM_URL -> put(name, agentEndpointOrigin(profile.streamUrl))
                SECONDARY_STREAM_URL -> put(name, agentEndpointOrigin(profile.secondaryStreamUrl))
                OBS_HOST -> put(name, profile.obsHost.takeIf(::validObsHost).orEmpty())
                else -> put(name, fields.getValue(name))
            }
        }
        put("streamKeySet", profile.streamKey.isNotBlank())
        put("secondaryStreamKeySet", profile.secondaryStreamKey.isNotBlank())
        put("obsPasswordSet", profile.obsPassword.isNotBlank())
        put("twitchChannelOauthTokenSet", profile.twitchChannelOauthToken.isNotBlank())
    }

    private fun validate(profile: StreamProfile) {
        require(profile.name.isNotBlank() && profile.name.length <= 160)
        require(profile.videoBitrateKbps in 1_000..15_000 && profile.videoFps in setOf(30, 60))
        require(profile.keyframeIntervalSeconds in 1..10)
        require((profile.obsPort.toIntOrNull() ?: 0) in 1..65_535)
        require(validObsHost(profile.obsHost))
        val issues = StreamConfigValidator.validate(
            profile.streamUrl,
            profile.streamKey,
            profile.streamUseTls,
            profile.secondaryStreamUrl,
            profile.secondaryStreamKey,
            profile.secondaryStreamUseTls,
        )
        if (issues.any { it.severity == ConfigIssueSeverity.ERROR }) throw AgentFailure("INVALID_STREAM_TARGET", -32602)
    }

    private fun checkDestination(
        original: JsonObject,
        changes: JsonObject,
        secret: String,
        key: String,
        vararg destinationFields: String,
    ) {
        if (secret.isNotBlank() && key !in changes &&
            destinationFields.any { it in changes && changes[it] != original[it] }
        ) {
            throw AgentFailure("CREDENTIAL_REPLACEMENT_REQUIRED")
        }
    }

    private fun encode(profile: StreamProfile) =
        json.encodeToJsonElement(StreamProfile.serializer(), profile) as JsonObject

    private fun validObsHost(host: String) =
        host.isNotBlank() && host.length <= 253 && host.none { it.isWhitespace() || it in "/?#@" }

    companion object {
        private const val OBS_HOST = "obsHost"
        private const val SECONDARY_STREAM_URL = "secondaryStreamUrl"
        private const val STREAM_URL = "streamUrl"
        private val json = Json { encodeDefaults = true }
        private val CREDENTIAL_FIELDS = setOf("streamKey", "secondaryStreamKey", "obsPassword", "twitchChannelOauthToken")
        private val PUBLIC_FIELDS = setOf(
            "id", "name", "platform", STREAM_URL, "streamUseTls", SECONDARY_STREAM_URL, "secondaryStreamUseTls",
            "encoderPreset", "videoCodecPreference", "encoderAutoFallback", "adaptiveBitrateEnabled", "streamPowerMode", "videoFps",
            "videoBitrateKbps", "keyframeIntervalSeconds", "lowLightBoostEnabled", "replayAudioMode",
            "twitchStreamTitle", "twitchStreamCategory", "obsRemoteEnabled", OBS_HOST, "obsPort", "obsUseTls",
        )
        private val MUTABLE_FIELDS = PUBLIC_FIELDS - "id" + CREDENTIAL_FIELDS

        val schema = buildJsonObject {
            put("fields", JsonArray(MUTABLE_FIELDS.map(::JsonPrimitive)))
            put("writeOnly", JsonArray(CREDENTIAL_FIELDS.map(::JsonPrimitive)))
            put("videoBitrateKbps", JsonArray(listOf(JsonPrimitive(1_000), JsonPrimitive(15_000))))
            put("keyframeIntervalSeconds", JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(10))))
            put("videoFps", JsonArray(listOf(JsonPrimitive(30), JsonPrimitive(60))))
        }
    }
}

internal fun AgentParameters.stringList(name: String): List<String> = array(name).map { value ->
    (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw AgentFailure("INVALID_ARRAY", -32602)
}

internal fun notFound(): Nothing = throw AgentFailure("NOT_FOUND")
