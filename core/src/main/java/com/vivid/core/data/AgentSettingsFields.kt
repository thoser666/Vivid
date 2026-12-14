package com.vivid.core.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.vivid.core.data.SettingsRepository.PrefKeys
import com.vivid.core.remote.AgentFailure
import com.vivid.core.remote.AgentParameters
import com.vivid.core.remote.AgentRevision
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import java.net.URI

/** The remote settings contract is an allowlist independent of Preferences key names. */
object AgentSettingsFields {
    private const val TYPE_STRING = "string"

    private val defaults = AppSettings()
    private val fields = listOf(
        enum("uiMode", PrefKeys.UI_MODE, defaults.uiMode),
        enum("appOrientation", PrefKeys.APP_ORIENTATION, defaults.appOrientation),
        enum("themeMode", PrefKeys.THEME_MODE, defaults.themeMode),
        enum("themeAccent", PrefKeys.THEME_ACCENT, defaults.themeAccent),
        enum("cameraMode", PrefKeys.CAMERA_MODE, defaults.cameraMode),
        number("cameraControls.zoomSpeed", PrefKeys.ZOOM_SPEED, defaults.cameraControls.zoomSpeed, 0.1f..10f),
        enum("cameraControls.stabilization", PrefKeys.STABILIZATION, defaults.cameraControls.stabilization),
        flag("cameraControls.mirrorFrontCamera", PrefKeys.MIRROR_FRONT, defaults.cameraControls.mirrorFrontCamera),
        presets("cameraControls.rearZoomPresets", PrefKeys.REAR_ZOOM_PRESETS, defaults.cameraControls.rearZoomPresets),
        presets("cameraControls.frontZoomPresets", PrefKeys.FRONT_ZOOM_PRESETS, defaults.cameraControls.frontZoomPresets),
        flag("localOverlays.showZoom", PrefKeys.LOCAL_ZOOM, defaults.localOverlays.showZoom),
        flag("localOverlays.showFps", PrefKeys.LOCAL_FPS, defaults.localOverlays.showFps),
        flag("localOverlays.showDuration", PrefKeys.LOCAL_DURATION, defaults.localOverlays.showDuration),
        flag("localOverlays.showScenes", PrefKeys.LOCAL_SCENES, defaults.localOverlays.showScenes),
        flag("localOverlays.showBitrate", PrefKeys.LOCAL_BITRATE, defaults.localOverlays.showBitrate),
        text("chatChannel", PrefKeys.CHAT_CHANNEL, defaults.chatChannel),
        flag("chatOverlayEnabled", PrefKeys.CHAT_OVERLAY_ENABLED, defaults.chatOverlayEnabled),
        text("youtubeChannelId", PrefKeys.YOUTUBE_CHANNEL_ID, defaults.youtubeChannelId),
        flag("youtubeChatEnabled", PrefKeys.YOUTUBE_CHAT_ENABLED, defaults.youtubeChatEnabled),
        text("kickChannel", PrefKeys.KICK_CHANNEL, defaults.kickChannel),
        flag("kickChatEnabled", PrefKeys.KICK_CHAT_ENABLED, defaults.kickChatEnabled),
        flag("emotesBttvEnabled", PrefKeys.EMOTES_BTTV_ENABLED, defaults.emotesBttvEnabled),
        flag("emotesFfzEnabled", PrefKeys.EMOTES_FFZ_ENABLED, defaults.emotesFfzEnabled),
        flag("emotes7tvEnabled", PrefKeys.EMOTES_7TV_ENABLED, defaults.emotes7tvEnabled),
        flag("chatOverlayHideDeleted", PrefKeys.CHAT_OVERLAY_HIDE_DELETED, defaults.chatOverlayHideDeleted),
        flag("chatOverlayAnimateNewMessages", PrefKeys.CHAT_OVERLAY_ANIMATE_NEW_MESSAGES, defaults.chatOverlayAnimateNewMessages),
        flag("chatOverlayHypeTrainEnabled", PrefKeys.CHAT_OVERLAY_HYPE_TRAIN_ENABLED, defaults.chatOverlayHypeTrainEnabled),
        integer("chatOverlayWidthDp", PrefKeys.CHAT_OVERLAY_WIDTH_DP, defaults.chatOverlayWidthDp, 100..400),
        integer("chatOverlayHeightDp", PrefKeys.CHAT_OVERLAY_HEIGHT_DP, defaults.chatOverlayHeightDp, 100..600),
        number("chatOverlayBackgroundAlpha", PrefKeys.CHAT_OVERLAY_BACKGROUND_ALPHA, defaults.chatOverlayBackgroundAlpha, 0f..1f),
        integer("chatOverlayFontSizeSp", PrefKeys.CHAT_OVERLAY_FONT_SIZE_SP, defaults.chatOverlayFontSizeSp, 8..20),
        flag("chatOverlayShowTimestamp", PrefKeys.CHAT_OVERLAY_SHOW_TIMESTAMP, defaults.chatOverlayShowTimestamp),
        color("chatOverlayUsernameColorHex", PrefKeys.CHAT_OVERLAY_USERNAME_COLOR_HEX, defaults.chatOverlayUsernameColorHex),
        color("chatOverlayTextColorHex", PrefKeys.CHAT_OVERLAY_TEXT_COLOR_HEX, defaults.chatOverlayTextColorHex),
        color("chatOverlayBackgroundColorHex", PrefKeys.CHAT_OVERLAY_BACKGROUND_COLOR_HEX, defaults.chatOverlayBackgroundColorHex),
        enum("chatOverlayPosition", PrefKeys.CHAT_OVERLAY_POSITION, defaults.chatOverlayPosition),
        flag("chatBotEnabled", PrefKeys.CHAT_BOT_ENABLED, defaults.chatBotEnabled),
        endpoint("chatBotApiBaseUrl", PrefKeys.CHAT_BOT_API_BASE_URL, defaults.chatBotApiBaseUrl),
        secret("chatBotApiKey", PrefKeys.CHAT_BOT_API_KEY, defaults.chatBotApiKey),
        text("chatBotModel", PrefKeys.CHAT_BOT_MODEL, defaults.chatBotModel),
        text("chatBotSystemPrompt", PrefKeys.CHAT_BOT_SYSTEM_PROMPT, defaults.chatBotSystemPrompt),
        duration("chatBotReplyCooldownSeconds", PrefKeys.CHAT_BOT_REPLY_COOLDOWN_SECONDS, defaults.chatBotReplyCooldownSeconds),
        flag("chatBotMentionsOnly", PrefKeys.CHAT_BOT_MENTIONS_ONLY, defaults.chatBotMentionsOnly),
        integer("chatBotMaxRepliesPerMinute", PrefKeys.CHAT_BOT_MAX_REPLIES_PER_MINUTE, defaults.chatBotMaxRepliesPerMinute),
        enum("chatBotMode", PrefKeys.CHAT_BOT_MODE, defaults.chatBotMode),
        text("chatBotLogin", PrefKeys.CHAT_BOT_LOGIN, defaults.chatBotLogin),
        secret("chatBotOauthToken", PrefKeys.CHAT_BOT_OAUTH_TOKEN, defaults.chatBotOauthToken),
        text("chatBotIgnoreBots", PrefKeys.CHAT_BOT_IGNORE_BOTS, defaults.chatBotIgnoreBots),
        enum("chatBotCommandScope", PrefKeys.CHAT_BOT_COMMAND_SCOPE, defaults.chatBotCommandScope),
        text("chatBotCommandPrefix", PrefKeys.CHAT_BOT_COMMAND_PREFIX, defaults.chatBotCommandPrefix),
        duration("chatBotPerViewerCooldownSeconds", PrefKeys.CHAT_BOT_PER_VIEWER_COOLDOWN_SECONDS, defaults.chatBotPerViewerCooldownSeconds),
        integer("chatBotPerViewerMaxReplies", PrefKeys.CHAT_BOT_PER_VIEWER_MAX_REPLIES, defaults.chatBotPerViewerMaxReplies),
        integer("chatBotMaxRepliesPerHour", PrefKeys.CHAT_BOT_MAX_REPLIES_PER_HOUR, defaults.chatBotMaxRepliesPerHour),
        text("chatBotLimitPreset", PrefKeys.CHAT_BOT_LIMIT_PRESET, defaults.chatBotLimitPreset),
        text("chatBotOwnerLogins", PrefKeys.CHAT_BOT_OWNER_LOGINS, defaults.chatBotOwnerLogins),
        endpoint("chatBotOwnerLlmBaseUrl", PrefKeys.CHAT_BOT_OWNER_LLM_BASE_URL, defaults.chatBotOwnerLlmBaseUrl),
        secret("chatBotOwnerLlmApiKey", PrefKeys.CHAT_BOT_OWNER_LLM_API_KEY, defaults.chatBotOwnerLlmApiKey),
        text("chatBotOwnerLlmModel", PrefKeys.CHAT_BOT_OWNER_LLM_MODEL, defaults.chatBotOwnerLlmModel),
        flag("chatBotOwnerWhisperReplies", PrefKeys.CHAT_BOT_OWNER_WHISPER_REPLIES, defaults.chatBotOwnerWhisperReplies),
        text("chatBotTwitchClientId", PrefKeys.CHAT_BOT_TWITCH_CLIENT_ID, defaults.chatBotTwitchClientId),
        flag("chatBotProfanityEnabled", PrefKeys.CHAT_BOT_PROFANITY_ENABLED, defaults.chatBotProfanityEnabled),
        text("chatBotProfanityCategories", PrefKeys.CHAT_BOT_PROFANITY_CATEGORIES, defaults.chatBotProfanityCategories),
        text("chatBotProfanityCustomWords", PrefKeys.CHAT_BOT_PROFANITY_CUSTOM_WORDS, defaults.chatBotProfanityCustomWords),
        text("chatBotProfanityExcludedWords", PrefKeys.CHAT_BOT_PROFANITY_EXCLUDED_WORDS, defaults.chatBotProfanityExcludedWords),
        flag("widgetEnabled", PrefKeys.WIDGET_ENABLED, defaults.widgetEnabled),
        flag("widgetShowTime", PrefKeys.WIDGET_SHOW_TIME, defaults.widgetShowTime),
        flag("widgetShowLocation", PrefKeys.WIDGET_SHOW_LOCATION, defaults.widgetShowLocation),
        flag("widgetShowSpeed", PrefKeys.WIDGET_SHOW_SPEED, defaults.widgetShowSpeed),
        flag("widgetShowAltitude", PrefKeys.WIDGET_SHOW_ALTITUDE, defaults.widgetShowAltitude),
        text("widgetTemplate", PrefKeys.WIDGET_TEMPLATE, defaults.widgetTemplate),
        flag("batteryEnabled", PrefKeys.BATTERY_ENABLED, defaults.batteryEnabled),
        flag("batteryShowIcon", PrefKeys.BATTERY_SHOW_ICON, defaults.batteryShowIcon),
        flag("batteryShowPercent", PrefKeys.BATTERY_SHOW_PERCENT, defaults.batteryShowPercent),
        integer("batteryLowThresholdPercent", PrefKeys.BATTERY_LOW_THRESHOLD, defaults.batteryLowThresholdPercent, 5..50),
        flag("gridOverlayEnabled", PrefKeys.GRID_OVERLAY_ENABLED, defaults.gridOverlayEnabled),
        integer("gridOverlaySpacingDp", PrefKeys.GRID_OVERLAY_SPACING_DP, defaults.gridOverlaySpacingDp, 10..100),
        flag("imageWidgetEnabled", PrefKeys.IMAGE_WIDGET_ENABLED, defaults.imageWidgetEnabled),
        integer("imageWidgetSizeDp", PrefKeys.IMAGE_WIDGET_SIZE_DP, defaults.imageWidgetSizeDp, 20..400),
        number("imageWidgetOpacity", PrefKeys.IMAGE_WIDGET_OPACITY, defaults.imageWidgetOpacity, 0f..1f),
        flag("qrCodeWidgetEnabled", PrefKeys.QR_CODE_WIDGET_ENABLED, defaults.qrCodeWidgetEnabled),
        text("qrCodeWidgetContent", PrefKeys.QR_CODE_WIDGET_CONTENT, defaults.qrCodeWidgetContent),
        integer("qrCodeWidgetSizeDp", PrefKeys.QR_CODE_WIDGET_SIZE_DP, defaults.qrCodeWidgetSizeDp, 120..600),
        number("qrCodeWidgetOpacity", PrefKeys.QR_CODE_WIDGET_OPACITY, defaults.qrCodeWidgetOpacity, 0f..1f),
        flag("slideshowWidgetEnabled", PrefKeys.SLIDESHOW_WIDGET_ENABLED, defaults.slideshowWidgetEnabled),
        integer("slideshowWidgetIntervalSeconds", PrefKeys.SLIDESHOW_WIDGET_INTERVAL_SECONDS, defaults.slideshowWidgetIntervalSeconds, 5..3600),
        integer("slideshowWidgetSizeDp", PrefKeys.SLIDESHOW_WIDGET_SIZE_DP, defaults.slideshowWidgetSizeDp, 120..600),
        number("slideshowWidgetOpacity", PrefKeys.SLIDESHOW_WIDGET_OPACITY, defaults.slideshowWidgetOpacity, 0f..1f),
        flag("pomodoroEnabled", PrefKeys.POMODORO_ENABLED, defaults.pomodoroEnabled),
        integer("pomodoroWorkDurationMinutes", PrefKeys.POMODORO_WORK_DURATION, defaults.pomodoroWorkDurationMinutes, 1..120),
        integer("pomodoroBreakDurationMinutes", PrefKeys.POMODORO_BREAK_DURATION, defaults.pomodoroBreakDurationMinutes, 1..60),
        flag("subtitlesEnabled", PrefKeys.SUBTITLES_ENABLED, defaults.subtitlesEnabled),
        flag("sentryEnabled", PrefKeys.SENTRY_ENABLED, defaults.sentryEnabled),
        integer("logsRetentionDays", PrefKeys.LOGS_RETENTION_DAYS, defaults.logsRetentionDays, 1..30),
    ).associateBy { it.name }

    fun schema(includeTelemetry: Boolean): JsonObject = buildJsonObject {
        exposed(includeTelemetry).forEach { (name, field) -> put(name, field.schema) }
    }

    internal fun snapshot(prefs: Preferences, includeTelemetry: Boolean): JsonObject =
        buildJsonObject {
            put("revision", revision(prefs, includeTelemetry))
            put(
                "values",
                buildJsonObject {
                    exposed(includeTelemetry).forEach { (name, field) -> put(name, field.read(prefs)) }
                },
            )
        }

    internal fun update(
        prefs: MutablePreferences,
        expected: String,
        changes: JsonObject,
        allowCredentials: Boolean,
        includeTelemetry: Boolean,
    ) {
        AgentRevision.check(expected, revision(prefs, includeTelemetry))
        val allowed = exposed(includeTelemetry)
        require(changes.isNotEmpty() && changes.keys.all { it in allowed })
        requireReplacement(
            prefs,
            changes,
            "chatBotApiBaseUrl",
            PrefKeys.CHAT_BOT_API_BASE_URL,
            defaults.chatBotApiBaseUrl,
            "chatBotApiKey",
            PrefKeys.CHAT_BOT_API_KEY,
        )
        requireReplacement(
            prefs,
            changes,
            "chatBotOwnerLlmBaseUrl",
            PrefKeys.CHAT_BOT_OWNER_LLM_BASE_URL,
            defaults.chatBotOwnerLlmBaseUrl,
            "chatBotOwnerLlmApiKey",
            PrefKeys.CHAT_BOT_OWNER_LLM_API_KEY,
        )
        requireReplacement(
            prefs,
            changes,
            "chatBotLogin",
            PrefKeys.CHAT_BOT_LOGIN,
            defaults.chatBotLogin,
            "chatBotOauthToken",
            PrefKeys.CHAT_BOT_OAUTH_TOKEN,
        )
        val input = AgentParameters(changes, emptySet())
        changes.keys.forEach { name ->
            val field = allowed.getValue(name)
            if (field.secret && !allowCredentials) throw AgentFailure("FORBIDDEN")
            field.write(prefs, input)
        }
    }

    private fun exposed(includeTelemetry: Boolean) =
        if (includeTelemetry) fields else fields - "sentryEnabled"

    private fun revision(prefs: Preferences, includeTelemetry: Boolean): String =
        AgentRevision.of(
            "settings",
            buildJsonObject {
                exposed(includeTelemetry).forEach { (name, field) -> put(name, field.raw(prefs)) }
            }.toString(),
        )

    private fun requireReplacement(
        prefs: Preferences,
        changes: JsonObject,
        endpointName: String,
        endpointKey: Preferences.Key<String>,
        default: String,
        secretName: String,
        secretKey: Preferences.Key<String>,
    ) {
        val endpoint = changes[endpointName] ?: return
        if (endpoint != JsonPrimitive(prefs[endpointKey] ?: default) &&
            !prefs[secretKey].isNullOrBlank() && secretName !in changes
        ) {
            throw AgentFailure("CREDENTIAL_REPLACEMENT_REQUIRED")
        }
    }

    private class Field<T : Any>(
        val name: String,
        private val key: Preferences.Key<T>,
        private val default: T,
        val schema: JsonObject,
        private val parse: (AgentParameters) -> T,
        private val encode: (T) -> JsonElement,
        val secret: Boolean = false,
        private val redact: ((T) -> JsonElement)? = null,
    ) {
        fun read(prefs: Preferences): JsonElement = (redact ?: encode)(prefs[key] ?: default)
        fun raw(prefs: Preferences): JsonElement = encode(prefs[key] ?: default)
        fun write(prefs: MutablePreferences, parameters: AgentParameters) {
            prefs[key] = parse(parameters)
        }
    }

    private fun type(value: String) = buildJsonObject { put("type", value) }

    private fun flag(name: String, key: Preferences.Key<Boolean>, default: Boolean) =
        Field(name, key, default, type("boolean"), { it.boolean(name) }, ::JsonPrimitive)

    private fun text(name: String, key: Preferences.Key<String>, default: String) =
        Field(
            name,
            key,
            default,
            type(TYPE_STRING),
            { it.string(name).also { value -> require(value.length <= 16_384) } },
            ::JsonPrimitive,
        )

    private fun secret(name: String, key: Preferences.Key<String>, default: String) =
        Field(
            name,
            key,
            default,
            buildJsonObject {
                put("type", TYPE_STRING)
                put("writeOnly", true)
            },
            { it.string(name).also { value -> require(value.length <= 4096) } },
            ::JsonPrimitive,
            secret = true,
            redact = { JsonPrimitive(it.isNotBlank()) },
        )

    private fun color(name: String, key: Preferences.Key<String>, default: String) =
        Field(name, key, default, type(TYPE_STRING), {
            it.string(name).also { value -> require(Regex("#[0-9a-fA-F]{6}").matches(value)) }
        }, ::JsonPrimitive)

    private fun endpoint(name: String, key: Preferences.Key<String>, default: String) =
        Field(name, key, default, type(TYPE_STRING), {
            it.string(name).trim().also { value ->
                if (value.isNotEmpty() || default.isNotEmpty()) {
                    val uri = URI.create(value)
                    require(uri.scheme in setOf("http", "https") && uri.host != null && uri.userInfo == null)
                    require(uri.rawQuery == null && uri.rawFragment == null)
                }
            }
        }, ::JsonPrimitive, redact = { JsonPrimitive(agentEndpointOrigin(it)) })

    private fun integer(name: String, key: Preferences.Key<Int>, default: Int, range: IntRange = 0..Int.MAX_VALUE) =
        Field(
            name,
            key,
            default,
            buildJsonObject {
                put("type", "integer")
                put("minimum", range.first)
                put("maximum", range.last)
            },
            { it.int(name).also { value -> require(value in range) } },
            ::JsonPrimitive,
        )

    private fun duration(name: String, key: Preferences.Key<Long>, default: Long) =
        Field(name, key, default, type("integer"), { it.long(name).also { value -> require(value >= 0) } }, ::JsonPrimitive)

    private fun number(name: String, key: Preferences.Key<Float>, default: Float, range: ClosedFloatingPointRange<Float>) =
        Field(
            name,
            key,
            default,
            buildJsonObject {
                put("type", "number")
                put("minimum", range.start)
                put("maximum", range.endInclusive)
            },
            { it.float(name).also { value -> require(value in range) } },
            ::JsonPrimitive,
        )

    private inline fun <reified E : Enum<E>> enum(name: String, key: Preferences.Key<String>, default: E) =
        Field(
            name,
            key,
            default.name,
            buildJsonObject {
                put("type", TYPE_STRING)
                put("enum", JsonArray(enumValues<E>().map { JsonPrimitive(it.name) }))
            },
            { enumValueOf<E>(it.string(name)).name },
            ::JsonPrimitive,
        )

    private fun presets(name: String, key: Preferences.Key<String>, default: List<Float>) =
        Field(name, key, default.joinToString(","), type("array"), { input ->
            val values = input.array(name).map { value ->
                (value as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull
                    ?: throw AgentFailure("INVALID_ZOOM_PRESET", -32602)
            }
            require(values == CameraControlSettings.validPresets(values))
            values.joinToString(",")
        }, { value -> JsonArray(value.split(',').mapNotNull { it.toFloatOrNull()?.let(::JsonPrimitive) }) })
}

fun agentEndpointOrigin(value: String): String =
    runCatching {
        val uri = URI.create(value)
        if (uri.host == null) "" else URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString()
    }.getOrDefault("")
