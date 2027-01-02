package com.vivid.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.vivid.core.remote.AgentRevision
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

// SettingsRepository.kt
@Singleton
class SettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    internal object PrefKeys {
        val LOCAL_ZOOM = booleanPreferencesKey("local_overlay_zoom")
        val LOCAL_FPS = booleanPreferencesKey("local_overlay_fps")
        val LOCAL_DURATION = booleanPreferencesKey("local_overlay_duration")
        val LOCAL_SCENES = booleanPreferencesKey("local_overlay_scenes")
        val LOCAL_BITRATE = booleanPreferencesKey("local_overlay_bitrate")
        val STREAM_URL = stringPreferencesKey("stream_url")
        val STREAM_KEY = stringPreferencesKey("stream_key")
        val STREAM_USE_TLS = booleanPreferencesKey("stream_use_tls")
        val SECONDARY_STREAM_URL = stringPreferencesKey("secondary_stream_url")
        val SECONDARY_STREAM_KEY = stringPreferencesKey("secondary_stream_key")
        val SECONDARY_STREAM_USE_TLS = booleanPreferencesKey("secondary_stream_use_tls")
        val OBS_HOST = stringPreferencesKey("obs_host")
        val OBS_PORT = stringPreferencesKey("obs_port")
        val OBS_PASSWORD = stringPreferencesKey("obs_password")
        val OBS_USE_TLS = booleanPreferencesKey("obs_use_tls")
        val CHAT_CHANNEL = stringPreferencesKey("chat_channel")
        val CHAT_OVERLAY_ENABLED = booleanPreferencesKey("chat_overlay_enabled")
        val YOUTUBE_CHANNEL_ID = stringPreferencesKey("youtube_chat_channel_id")
        val YOUTUBE_CHAT_ENABLED = booleanPreferencesKey("youtube_chat_enabled")
        val KICK_CHANNEL = stringPreferencesKey("kick_chat_channel")
        val KICK_CHAT_ENABLED = booleanPreferencesKey("kick_chat_enabled")
        val CHAT_BOT_ENABLED = booleanPreferencesKey("chat_bot_enabled")
        val CHAT_BOT_API_BASE_URL = stringPreferencesKey("chat_bot_api_base_url")
        val CHAT_BOT_API_KEY = stringPreferencesKey("chat_bot_api_key")
        val CHAT_BOT_MODEL = stringPreferencesKey("chat_bot_model")
        val CHAT_BOT_SYSTEM_PROMPT = stringPreferencesKey("chat_bot_system_prompt")
        val CHAT_BOT_REPLY_COOLDOWN_SECONDS = longPreferencesKey("chat_bot_reply_cooldown_seconds")
        val CHAT_BOT_MENTIONS_ONLY = booleanPreferencesKey("chat_bot_mentions_only")
        val CHAT_BOT_MAX_REPLIES_PER_MINUTE = intPreferencesKey("chat_bot_max_replies_per_minute")
        val CHAT_BOT_MODE = stringPreferencesKey("chat_bot_mode")
        val CHAT_BOT_LOGIN = stringPreferencesKey("chat_bot_login")
        val CHAT_BOT_OAUTH_TOKEN = stringPreferencesKey("chat_bot_oauth_token")
        val CHAT_BOT_IGNORE_BOTS = stringPreferencesKey("chat_bot_ignore_bots")
        val CHAT_BOT_COMMAND_SCOPE = stringPreferencesKey("chat_bot_command_scope")
        val CHAT_BOT_COMMAND_PREFIX = stringPreferencesKey("chat_bot_command_prefix")
        val CHAT_BOT_PER_VIEWER_COOLDOWN_SECONDS = longPreferencesKey("chat_bot_per_viewer_cooldown_seconds")
        val CHAT_BOT_PER_VIEWER_MAX_REPLIES = intPreferencesKey("chat_bot_per_viewer_max_replies")
        val CHAT_BOT_MAX_REPLIES_PER_HOUR = intPreferencesKey("chat_bot_max_replies_per_hour")
        val CHAT_BOT_LIMIT_PRESET = stringPreferencesKey("chat_bot_limit_preset")
        val CHAT_BOT_OWNER_LOGINS = stringPreferencesKey("chat_bot_owner_logins")
        val CHAT_BOT_OWNER_LLM_BASE_URL = stringPreferencesKey("chat_bot_owner_llm_base_url")
        val CHAT_BOT_OWNER_LLM_API_KEY = stringPreferencesKey("chat_bot_owner_llm_api_key")
        val CHAT_BOT_OWNER_LLM_MODEL = stringPreferencesKey("chat_bot_owner_llm_model")
        val CHAT_BOT_OWNER_WHISPER_REPLIES = booleanPreferencesKey("chat_bot_owner_whisper_replies")
        val CHAT_BOT_TWITCH_CLIENT_ID = stringPreferencesKey("chat_bot_twitch_client_id")
        val TWITCH_CHANNEL_OAUTH_TOKEN = stringPreferencesKey("twitch_channel_oauth_token")
        val TWITCH_STREAM_TITLE = stringPreferencesKey("twitch_stream_title")
        val TWITCH_STREAM_CATEGORY = stringPreferencesKey("twitch_stream_category")
        val CHAT_BOT_PROFANITY_ENABLED = booleanPreferencesKey("chat_bot_profanity_enabled")
        val CHAT_BOT_PROFANITY_CATEGORIES = stringPreferencesKey("chat_bot_profanity_categories")
        val CHAT_BOT_PROFANITY_CUSTOM_WORDS = stringPreferencesKey("chat_bot_profanity_custom_words")
        val CHAT_BOT_PROFANITY_EXCLUDED_WORDS = stringPreferencesKey("chat_bot_profanity_excluded_words")
        val WIDGET_ENABLED = booleanPreferencesKey("widget_enabled")
        val WIDGET_SHOW_TIME = booleanPreferencesKey("widget_show_time")
        val WIDGET_SHOW_LOCATION = booleanPreferencesKey("widget_show_location")
        val WIDGET_SHOW_SPEED = booleanPreferencesKey("widget_show_speed")
        val WIDGET_SHOW_ALTITUDE = booleanPreferencesKey("widget_show_altitude")
        val WIDGET_TEMPLATE = stringPreferencesKey("widget_template")
        val BATTERY_ENABLED = booleanPreferencesKey("battery_enabled")
        val BATTERY_SHOW_ICON = booleanPreferencesKey("battery_show_icon")
        val BATTERY_SHOW_PERCENT = booleanPreferencesKey("battery_show_percent")
        val BATTERY_LOW_THRESHOLD = intPreferencesKey("battery_low_threshold")
        val GRID_OVERLAY_ENABLED = booleanPreferencesKey("grid_overlay_enabled")
        val GRID_OVERLAY_SPACING_DP = intPreferencesKey("grid_overlay_spacing_dp")
        val IMAGE_WIDGET_ENABLED = booleanPreferencesKey("image_widget_enabled")
        val IMAGE_WIDGET_URI = stringPreferencesKey("image_widget_uri")
        val IMAGE_WIDGET_SIZE_DP = intPreferencesKey("image_widget_size_dp")
        val IMAGE_WIDGET_OPACITY = floatPreferencesKey("image_widget_opacity")
        val QR_CODE_WIDGET_ENABLED = booleanPreferencesKey("qr_code_widget_enabled")
        val QR_CODE_WIDGET_CONTENT = stringPreferencesKey("qr_code_widget_content")
        val QR_CODE_WIDGET_SIZE_DP = intPreferencesKey("qr_code_widget_size_dp")
        val QR_CODE_WIDGET_OPACITY = floatPreferencesKey("qr_code_widget_opacity")
        val SLIDESHOW_WIDGET_ENABLED = booleanPreferencesKey("slideshow_widget_enabled")
        val SLIDESHOW_WIDGET_URIS = stringPreferencesKey("slideshow_widget_uris")
        val SLIDESHOW_WIDGET_INTERVAL_SECONDS = intPreferencesKey("slideshow_widget_interval_seconds")
        val SLIDESHOW_WIDGET_SIZE_DP = intPreferencesKey("slideshow_widget_size_dp")
        val SLIDESHOW_WIDGET_OPACITY = floatPreferencesKey("slideshow_widget_opacity")
        val POMODORO_ENABLED = booleanPreferencesKey("pomodoro_enabled")
        val POMODORO_WORK_DURATION = intPreferencesKey("pomodoro_work_duration")
        val POMODORO_BREAK_DURATION = intPreferencesKey("pomodoro_break_duration")
        val SENTRY_ENABLED = booleanPreferencesKey("sentry_enabled")
        val REMOTE_CONTROL_ENABLED = booleanPreferencesKey("remote_control_enabled")
        val REPLAY_AUDIO_MODE = stringPreferencesKey("replay_audio_mode")
        val ZOOM_SPEED = floatPreferencesKey("camera_zoom_speed")
        val REAR_ZOOM_PRESETS = stringPreferencesKey("camera_rear_zoom_presets")
        val FRONT_ZOOM_PRESETS = stringPreferencesKey("camera_front_zoom_presets")
        val STABILIZATION = stringPreferencesKey("camera_stabilization")
        val MIRROR_FRONT = booleanPreferencesKey("camera_mirror_front")
        val CAMERA_MODE = stringPreferencesKey("camera_mode")
        val ENCODER_PRESET = stringPreferencesKey("encoder_preset")
        val ENCODER_CODEC_PREFERENCE = stringPreferencesKey("encoder_codec_preference")
        val ENCODER_AUTO_FALLBACK = booleanPreferencesKey("encoder_auto_fallback")
        val ADAPTIVE_BITRATE_ENABLED = booleanPreferencesKey("adaptive_bitrate_enabled")
        val STREAM_POWER_MODE = stringPreferencesKey("stream_power_mode")
        val SUBTITLES_ENABLED = booleanPreferencesKey("subtitles_enabled")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val APP_ORIENTATION = stringPreferencesKey("app_orientation")
        val THEME_ACCENT = stringPreferencesKey("theme_accent")
        val UI_MODE = stringPreferencesKey("ui_mode")
        val LOGS_RETENTION_DAYS = intPreferencesKey("logs_retention_days")
        val EMOTES_BTTV_ENABLED = booleanPreferencesKey("emotes_bttv_enabled")
        val EMOTES_FFZ_ENABLED = booleanPreferencesKey("emotes_ffz_enabled")
        val EMOTES_7TV_ENABLED = booleanPreferencesKey("emotes_7tv_enabled")
        val CHAT_OVERLAY_HIDE_DELETED = booleanPreferencesKey("chat_overlay_hide_deleted")
        val CHAT_OVERLAY_ANIMATE_NEW_MESSAGES = booleanPreferencesKey("chat_overlay_animate_new_messages")
        val CHAT_OVERLAY_HYPE_TRAIN_ENABLED = booleanPreferencesKey("chat_overlay_hype_train_enabled")
        val CHAT_OVERLAY_WIDTH_DP = intPreferencesKey("chat_overlay_width_dp")
        val CHAT_OVERLAY_HEIGHT_DP = intPreferencesKey("chat_overlay_height_dp")
        val CHAT_OVERLAY_BACKGROUND_ALPHA = floatPreferencesKey("chat_overlay_background_alpha")
        val CHAT_OVERLAY_FONT_SIZE_SP = intPreferencesKey("chat_overlay_font_size_sp")
        val CHAT_OVERLAY_SHOW_TIMESTAMP = booleanPreferencesKey("chat_overlay_show_timestamp")
        val CHAT_OVERLAY_USERNAME_COLOR_HEX = stringPreferencesKey("chat_overlay_username_color_hex")
        val CHAT_OVERLAY_TEXT_COLOR_HEX = stringPreferencesKey("chat_overlay_text_color_hex")
        val CHAT_OVERLAY_BACKGROUND_COLOR_HEX = stringPreferencesKey("chat_overlay_background_color_hex")
        val CHAT_OVERLAY_POSITION = stringPreferencesKey("chat_overlay_position")
    }

    private fun readLegacySettings(prefs: Preferences): AppSettings {
        fun <T> read(key: Preferences.Key<T>, default: T): T = prefs[key] ?: default

        val streamData = StreamPrefs(
            url = read(PrefKeys.STREAM_URL, ""),
            key = read(PrefKeys.STREAM_KEY, ""),
            useTls = read(PrefKeys.STREAM_USE_TLS, false),
            secondaryUrl = read(PrefKeys.SECONDARY_STREAM_URL, ""),
            secondaryKey = read(PrefKeys.SECONDARY_STREAM_KEY, ""),
            secondaryUseTls = read(PrefKeys.SECONDARY_STREAM_USE_TLS, false),
        )
        val obsData = ObsPrefs(
            host = read(PrefKeys.OBS_HOST, "localhost"),
            port = read(PrefKeys.OBS_PORT, "4455"),
            password = read(PrefKeys.OBS_PASSWORD, ""),
            useTls = read(PrefKeys.OBS_USE_TLS, false),
        )
        val chatData = ChatPrefs(
            channel = read(PrefKeys.CHAT_CHANNEL, ""),
            overlayEnabled = read(PrefKeys.CHAT_OVERLAY_ENABLED, false),
            youtubeChannelId = read(PrefKeys.YOUTUBE_CHANNEL_ID, ""),
            youtubeChatEnabled = read(PrefKeys.YOUTUBE_CHAT_ENABLED, false),
            kickChannel = read(PrefKeys.KICK_CHANNEL, ""),
            kickChatEnabled = read(PrefKeys.KICK_CHAT_ENABLED, false),
            twitchChannelOauthToken = read(PrefKeys.TWITCH_CHANNEL_OAUTH_TOKEN, ""),
            twitchStreamTitle = read(PrefKeys.TWITCH_STREAM_TITLE, ""),
            twitchStreamCategory = read(PrefKeys.TWITCH_STREAM_CATEGORY, ""),
        )
        val chatBotData = ChatBotPrefs(
            enabled = read(PrefKeys.CHAT_BOT_ENABLED, false),
            apiBaseUrl = read(PrefKeys.CHAT_BOT_API_BASE_URL, "https://api.openai.com"),
            apiKey = read(PrefKeys.CHAT_BOT_API_KEY, ""),
            model = read(PrefKeys.CHAT_BOT_MODEL, "gpt-4o-mini"),
            systemPrompt = read(PrefKeys.CHAT_BOT_SYSTEM_PROMPT, ""),
            replyCooldownSeconds = read(PrefKeys.CHAT_BOT_REPLY_COOLDOWN_SECONDS, 8L),
            mentionsOnly = read(PrefKeys.CHAT_BOT_MENTIONS_ONLY, true),
            maxRepliesPerMinute = read(PrefKeys.CHAT_BOT_MAX_REPLIES_PER_MINUTE, 10),
            mode = ChatBotMode.fromName(prefs[PrefKeys.CHAT_BOT_MODE]),
            login = read(PrefKeys.CHAT_BOT_LOGIN, ""),
            oauthToken = read(PrefKeys.CHAT_BOT_OAUTH_TOKEN, ""),
            ignoreBots = read(PrefKeys.CHAT_BOT_IGNORE_BOTS, ""),
            commandScope = ChatBotCommandScope.fromName(prefs[PrefKeys.CHAT_BOT_COMMAND_SCOPE]),
            commandPrefix = read(PrefKeys.CHAT_BOT_COMMAND_PREFIX, ""),
            perViewerCooldownSeconds = read(PrefKeys.CHAT_BOT_PER_VIEWER_COOLDOWN_SECONDS, 60L),
            perViewerMaxReplies = read(PrefKeys.CHAT_BOT_PER_VIEWER_MAX_REPLIES, 0),
            maxRepliesPerHour = read(PrefKeys.CHAT_BOT_MAX_REPLIES_PER_HOUR, 0),
            limitPreset = read(PrefKeys.CHAT_BOT_LIMIT_PRESET, "CUSTOM"),
            ownerLogins = read(PrefKeys.CHAT_BOT_OWNER_LOGINS, ""),
            ownerLlmBaseUrl = read(PrefKeys.CHAT_BOT_OWNER_LLM_BASE_URL, ""),
            ownerLlmApiKey = read(PrefKeys.CHAT_BOT_OWNER_LLM_API_KEY, ""),
            ownerLlmModel = read(PrefKeys.CHAT_BOT_OWNER_LLM_MODEL, ""),
            ownerWhisperReplies = read(PrefKeys.CHAT_BOT_OWNER_WHISPER_REPLIES, true),
            twitchClientId = read(PrefKeys.CHAT_BOT_TWITCH_CLIENT_ID, ""),
            profanityEnabled = read(PrefKeys.CHAT_BOT_PROFANITY_ENABLED, true),
            profanityCategories = read(PrefKeys.CHAT_BOT_PROFANITY_CATEGORIES, "SLURS,SEXUAL,HOSTILITY,PROFANITY"),
            profanityCustomWords = read(PrefKeys.CHAT_BOT_PROFANITY_CUSTOM_WORDS, ""),
            profanityExcludedWords = read(PrefKeys.CHAT_BOT_PROFANITY_EXCLUDED_WORDS, ""),
        )
        val widgetData = WidgetPrefs(
            enabled = read(PrefKeys.WIDGET_ENABLED, false),
            showTime = read(PrefKeys.WIDGET_SHOW_TIME, true),
            showLocation = read(PrefKeys.WIDGET_SHOW_LOCATION, true),
            showSpeed = read(PrefKeys.WIDGET_SHOW_SPEED, true),
            showAltitude = read(PrefKeys.WIDGET_SHOW_ALTITUDE, false),
            template = read(PrefKeys.WIDGET_TEMPLATE, ""),
            batteryEnabled = read(PrefKeys.BATTERY_ENABLED, false),
            batteryShowIcon = read(PrefKeys.BATTERY_SHOW_ICON, true),
            batteryShowPercent = read(PrefKeys.BATTERY_SHOW_PERCENT, true),
            batteryLowThresholdPercent = read(PrefKeys.BATTERY_LOW_THRESHOLD, 15),
            gridOverlayEnabled = read(PrefKeys.GRID_OVERLAY_ENABLED, false),
            gridOverlaySpacingDp = read(PrefKeys.GRID_OVERLAY_SPACING_DP, 40),
            imageWidgetEnabled = read(PrefKeys.IMAGE_WIDGET_ENABLED, false),
            imageWidgetUri = read(PrefKeys.IMAGE_WIDGET_URI, ""),
            imageWidgetSizeDp = read(PrefKeys.IMAGE_WIDGET_SIZE_DP, 100),
            imageWidgetOpacity = read(PrefKeys.IMAGE_WIDGET_OPACITY, 0.8f),
            qrCodeWidgetEnabled = read(PrefKeys.QR_CODE_WIDGET_ENABLED, false),
            qrCodeWidgetContent = read(PrefKeys.QR_CODE_WIDGET_CONTENT, ""),
            qrCodeWidgetSizeDp = read(PrefKeys.QR_CODE_WIDGET_SIZE_DP, 180),
            qrCodeWidgetOpacity = read(PrefKeys.QR_CODE_WIDGET_OPACITY, 0.95f),
            slideshowWidgetEnabled = read(PrefKeys.SLIDESHOW_WIDGET_ENABLED, false),
            slideshowWidgetUris = read(PrefKeys.SLIDESHOW_WIDGET_URIS, ""),
            slideshowWidgetIntervalSeconds = read(PrefKeys.SLIDESHOW_WIDGET_INTERVAL_SECONDS, 30),
            slideshowWidgetSizeDp = read(PrefKeys.SLIDESHOW_WIDGET_SIZE_DP, 240),
            slideshowWidgetOpacity = read(PrefKeys.SLIDESHOW_WIDGET_OPACITY, 1f),
            pomodoroEnabled = read(PrefKeys.POMODORO_ENABLED, false),
            pomodoroWorkDurationMinutes = read(PrefKeys.POMODORO_WORK_DURATION, 25),
            pomodoroBreakDurationMinutes = read(PrefKeys.POMODORO_BREAK_DURATION, 5),
            replayAudioMode = ReplayAudioMode.fromName(prefs[PrefKeys.REPLAY_AUDIO_MODE]),
            cameraMode = CameraMode.fromName(prefs[PrefKeys.CAMERA_MODE]),
            encoderPreset = EncoderPreset.fromName(prefs[PrefKeys.ENCODER_PRESET]),
            encoderCodecPreference = VideoCodecPreference.fromName(
                prefs[PrefKeys.ENCODER_CODEC_PREFERENCE],
            ),
            encoderAutoFallback = read(PrefKeys.ENCODER_AUTO_FALLBACK, true),
            adaptiveBitrateEnabled = read(PrefKeys.ADAPTIVE_BITRATE_ENABLED, false),
            streamPowerMode = StreamingPowerMode.fromName(prefs[PrefKeys.STREAM_POWER_MODE]),
            subtitlesEnabled = read(PrefKeys.SUBTITLES_ENABLED, false),
        )
        val themeData = ThemePrefs(
            orientation = AppOrientation.fromName(prefs[PrefKeys.APP_ORIENTATION]),
            mode = ThemeMode.fromName(prefs[PrefKeys.THEME_MODE]),
            accent = AccentColor.fromName(prefs[PrefKeys.THEME_ACCENT]),
            uiMode = UiMode.fromName(prefs[PrefKeys.UI_MODE]),
        )
        val privacy = PrivacyPrefs(
            sentryEnabled = read(PrefKeys.SENTRY_ENABLED, true),
            remoteControlEnabled = read(PrefKeys.REMOTE_CONTROL_ENABLED, true),
        )
        val emotePrefs = EmotePrefs(
            bttvEnabled = read(PrefKeys.EMOTES_BTTV_ENABLED, true),
            ffzEnabled = read(PrefKeys.EMOTES_FFZ_ENABLED, true),
            sevenTvEnabled = read(PrefKeys.EMOTES_7TV_ENABLED, true),
            chatOverlayHideDeleted = read(PrefKeys.CHAT_OVERLAY_HIDE_DELETED, true),
            chatOverlayAnimateNewMessages = read(PrefKeys.CHAT_OVERLAY_ANIMATE_NEW_MESSAGES, true),
            chatOverlayHypeTrainEnabled = read(PrefKeys.CHAT_OVERLAY_HYPE_TRAIN_ENABLED, true),
            chatOverlayWidthDp = read(PrefKeys.CHAT_OVERLAY_WIDTH_DP, 240),
            chatOverlayHeightDp = read(PrefKeys.CHAT_OVERLAY_HEIGHT_DP, 300),
            chatOverlayBackgroundAlpha = read(PrefKeys.CHAT_OVERLAY_BACKGROUND_ALPHA, 0.5f),
            chatOverlayFontSizeSp = read(PrefKeys.CHAT_OVERLAY_FONT_SIZE_SP, 12),
            chatOverlayShowTimestamp = read(PrefKeys.CHAT_OVERLAY_SHOW_TIMESTAMP, true),
            chatOverlayUsernameColorHex = read(PrefKeys.CHAT_OVERLAY_USERNAME_COLOR_HEX, "#B39DDB"),
            chatOverlayTextColorHex = read(PrefKeys.CHAT_OVERLAY_TEXT_COLOR_HEX, "#FFFFFF"),
            chatOverlayBackgroundColorHex = read(PrefKeys.CHAT_OVERLAY_BACKGROUND_COLOR_HEX, "#000000"),
            chatOverlayPosition = ChatOverlayPosition.fromName(prefs[PrefKeys.CHAT_OVERLAY_POSITION]),
        )
        val logsRetentionDays = read(PrefKeys.LOGS_RETENTION_DAYS, 7)
        val settings = AppSettings(
            streamUrl = streamData.url,
            streamKey = streamData.key,
            streamUseTls = streamData.useTls,
            secondaryStreamUrl = streamData.secondaryUrl,
            secondaryStreamKey = streamData.secondaryKey,
            secondaryStreamUseTls = streamData.secondaryUseTls,
            obsHost = obsData.host,
            obsPort = obsData.port,
            obsPassword = obsData.password,
            obsUseTls = obsData.useTls,
            chatChannel = chatData.channel,
            chatOverlayEnabled = chatData.overlayEnabled,
            youtubeChannelId = chatData.youtubeChannelId,
            youtubeChatEnabled = chatData.youtubeChatEnabled,
            kickChannel = chatData.kickChannel,
            kickChatEnabled = chatData.kickChatEnabled,
            chatBotEnabled = chatBotData.enabled,
            chatBotApiBaseUrl = chatBotData.apiBaseUrl,
            chatBotApiKey = chatBotData.apiKey,
            chatBotModel = chatBotData.model,
            chatBotSystemPrompt = chatBotData.systemPrompt,
            chatBotReplyCooldownSeconds = chatBotData.replyCooldownSeconds,
            chatBotMentionsOnly = chatBotData.mentionsOnly,
            chatBotMaxRepliesPerMinute = chatBotData.maxRepliesPerMinute,
            chatBotMode = chatBotData.mode,
            chatBotLogin = chatBotData.login,
            chatBotOauthToken = chatBotData.oauthToken,
            chatBotIgnoreBots = chatBotData.ignoreBots,
            chatBotCommandScope = chatBotData.commandScope,
            chatBotCommandPrefix = chatBotData.commandPrefix,
            chatBotPerViewerCooldownSeconds = chatBotData.perViewerCooldownSeconds,
            chatBotPerViewerMaxReplies = chatBotData.perViewerMaxReplies,
            chatBotMaxRepliesPerHour = chatBotData.maxRepliesPerHour,
            chatBotLimitPreset = chatBotData.limitPreset,
            chatBotOwnerLogins = chatBotData.ownerLogins,
            chatBotOwnerLlmBaseUrl = chatBotData.ownerLlmBaseUrl,
            chatBotOwnerLlmApiKey = chatBotData.ownerLlmApiKey,
            chatBotOwnerLlmModel = chatBotData.ownerLlmModel,
            chatBotOwnerWhisperReplies = chatBotData.ownerWhisperReplies,
            chatBotTwitchClientId = chatBotData.twitchClientId,
            twitchChannelOauthToken = chatData.twitchChannelOauthToken,
            twitchStreamTitle = chatData.twitchStreamTitle,
            twitchStreamCategory = chatData.twitchStreamCategory,
            chatBotProfanityEnabled = chatBotData.profanityEnabled,
            chatBotProfanityCategories = chatBotData.profanityCategories,
            chatBotProfanityCustomWords = chatBotData.profanityCustomWords,
            chatBotProfanityExcludedWords = chatBotData.profanityExcludedWords,
            widgetEnabled = widgetData.enabled,
            widgetShowTime = widgetData.showTime,
            widgetShowLocation = widgetData.showLocation,
            widgetShowSpeed = widgetData.showSpeed,
            widgetShowAltitude = widgetData.showAltitude,
            widgetTemplate = widgetData.template,
            batteryEnabled = widgetData.batteryEnabled,
            batteryShowIcon = widgetData.batteryShowIcon,
            batteryShowPercent = widgetData.batteryShowPercent,
            batteryLowThresholdPercent = widgetData.batteryLowThresholdPercent,
            gridOverlayEnabled = widgetData.gridOverlayEnabled,
            gridOverlaySpacingDp = widgetData.gridOverlaySpacingDp,
            imageWidgetEnabled = widgetData.imageWidgetEnabled,
            imageWidgetUri = widgetData.imageWidgetUri,
            imageWidgetSizeDp = widgetData.imageWidgetSizeDp,
            imageWidgetOpacity = widgetData.imageWidgetOpacity,
            qrCodeWidgetEnabled = widgetData.qrCodeWidgetEnabled,
            qrCodeWidgetContent = widgetData.qrCodeWidgetContent,
            qrCodeWidgetSizeDp = widgetData.qrCodeWidgetSizeDp,
            qrCodeWidgetOpacity = widgetData.qrCodeWidgetOpacity,
            slideshowWidgetEnabled = widgetData.slideshowWidgetEnabled,
            slideshowWidgetUris = widgetData.slideshowWidgetUris,
            slideshowWidgetIntervalSeconds = widgetData.slideshowWidgetIntervalSeconds,
            slideshowWidgetSizeDp = widgetData.slideshowWidgetSizeDp,
            slideshowWidgetOpacity = widgetData.slideshowWidgetOpacity,
            pomodoroEnabled = widgetData.pomodoroEnabled,
            pomodoroWorkDurationMinutes = widgetData.pomodoroWorkDurationMinutes,
            pomodoroBreakDurationMinutes = widgetData.pomodoroBreakDurationMinutes,
            replayAudioMode = widgetData.replayAudioMode,
            cameraMode = widgetData.cameraMode,
            encoderPreset = widgetData.encoderPreset,
            videoCodecPreference = widgetData.encoderCodecPreference,
            encoderAutoFallback = widgetData.encoderAutoFallback,
            adaptiveBitrateEnabled = widgetData.adaptiveBitrateEnabled,
            streamPowerMode = widgetData.streamPowerMode,
            subtitlesEnabled = widgetData.subtitlesEnabled,
        )

        return settings.copy(
            sentryEnabled = privacy.sentryEnabled,
            remoteControlEnabled = privacy.remoteControlEnabled,
            themeMode = themeData.mode,
            appOrientation = themeData.orientation,
            themeAccent = themeData.accent,
            uiMode = themeData.uiMode,
            logsRetentionDays = logsRetentionDays,
            emotesBttvEnabled = emotePrefs.bttvEnabled,
            emotesFfzEnabled = emotePrefs.ffzEnabled,
            emotes7tvEnabled = emotePrefs.sevenTvEnabled,
            chatOverlayHideDeleted = emotePrefs.chatOverlayHideDeleted,
            chatOverlayAnimateNewMessages = emotePrefs.chatOverlayAnimateNewMessages,
            chatOverlayHypeTrainEnabled = emotePrefs.chatOverlayHypeTrainEnabled,
            chatOverlayWidthDp = emotePrefs.chatOverlayWidthDp,
            chatOverlayHeightDp = emotePrefs.chatOverlayHeightDp,
            chatOverlayBackgroundAlpha = emotePrefs.chatOverlayBackgroundAlpha,
            chatOverlayFontSizeSp = emotePrefs.chatOverlayFontSizeSp,
            chatOverlayShowTimestamp = emotePrefs.chatOverlayShowTimestamp,
            chatOverlayUsernameColorHex = emotePrefs.chatOverlayUsernameColorHex,
            chatOverlayTextColorHex = emotePrefs.chatOverlayTextColorHex,
            chatOverlayBackgroundColorHex = emotePrefs.chatOverlayBackgroundColorHex,
            chatOverlayPosition = emotePrefs.chatOverlayPosition,
        )
    }

    private val profilesKey = stringPreferencesKey("stream_profiles_v1")
    private val activeProfileKey = stringPreferencesKey("active_stream_profile")
    private val profilesJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val profileSerializer = kotlinx.serialization.builtins.ListSerializer(StreamProfile.serializer())

    val appSettingsFlow: Flow<AppSettings> = dataStore.data.map(::readAppSettings)

    private fun readAppSettings(prefs: Preferences): AppSettings {
        val legacy = readLegacySettings(prefs).copy(cameraControls = prefs.cameraControls(), localOverlays = prefs.localOverlays())
        return if (prefs[profilesKey] == null) {
            // Existing installations retain their destination and settings as a named profile.
            if (legacy.streamUrl.isBlank()) {
                legacy
            } else {
                val host = runCatching { java.net.URI(legacy.streamUrl).host.orEmpty() }.getOrDefault("")
                val platform = when {
                    host.endsWith(".twitch.tv") -> StreamPlatformType.Twitch
                    host.endsWith(".youtube.com") -> StreamPlatformType.YouTube
                    host.endsWith(".kick.com") -> StreamPlatformType.Kick
                    else -> StreamPlatformType.Custom
                }
                legacy.copy(
                    streamProfiles = listOf(legacy.toStreamProfile("legacy", platform.name, platform)),
                    activeStreamId = "legacy",
                )
            }
        } else {
            val profiles = profilesJson.decodeFromString<List<StreamProfile>>(prefs[profilesKey]!!)
            val active = profiles.firstOrNull { it.id == prefs[activeProfileKey] }
            val base = legacy.copy(streamProfiles = profiles, activeStreamId = active?.id)
            active?.applyTo(base) ?: base.copy(
                streamUrl = "", streamKey = "",
                secondaryStreamUrl = "", secondaryStreamKey = "", obsRemoteEnabled = false,
            )
        }
    }

    /** Per-instance widget settings; credentials and unrelated app settings stay global. */
    fun widgetSettingsFlow(widgetId: String?): Flow<AppSettings> {
        if (widgetId == null) return appSettingsFlow
        return combine(appSettingsFlow, dataStore.data) { base, prefs ->
            val widget = SceneRepository.decodeWidgets(prefs).find { it.id == widgetId }
            val scene = SceneRepository.decodeScenes(prefs).find { it.id == prefs[SceneRepository.ACTIVE_SCENE_ID] }
            val visible = scene?.enabled == true && scene.widgets.orEmpty().any { it.widgetId == widgetId && it.enabled }
            (widget ?: StreamWidget(widgetId, "", WidgetType.TEXT, enabled = false)).settings(base, visible && widget?.enabled == true)
        }.distinctUntilChanged()
    }

    private fun Preferences.localOverlays() = LocalOverlaySettings(
        showZoom = this[PrefKeys.LOCAL_ZOOM] ?: true,
        showFps = this[PrefKeys.LOCAL_FPS] ?: true,
        showDuration = this[PrefKeys.LOCAL_DURATION] ?: true,
        showScenes = this[PrefKeys.LOCAL_SCENES] ?: true,
        showBitrate = this[PrefKeys.LOCAL_BITRATE] ?: true,
    )

    /** Atomic per-toggle edits preserve concurrent changes to the other local overlays. */
    suspend fun updateLocalOverlays(update: (LocalOverlaySettings) -> LocalOverlaySettings) {
        dataStore.edit { prefs ->
            val settings = update(prefs.localOverlays())
            prefs[PrefKeys.LOCAL_ZOOM] = settings.showZoom
            prefs[PrefKeys.LOCAL_FPS] = settings.showFps
            prefs[PrefKeys.LOCAL_DURATION] = settings.showDuration
            prefs[PrefKeys.LOCAL_SCENES] = settings.showScenes
            prefs[PrefKeys.LOCAL_BITRATE] = settings.showBitrate
        }
    }

    private fun Preferences.cameraControls(): CameraControlSettings {
        val defaults = CameraControlSettings()
        fun presets(key: Preferences.Key<String>, fallback: List<Float>): List<Float> =
            this[key]?.split(",")?.mapNotNull { it.toFloatOrNull() } ?: fallback
        return CameraControlSettings(
            zoomSpeed = this[PrefKeys.ZOOM_SPEED] ?: defaults.zoomSpeed,
            rearZoomPresets = presets(PrefKeys.REAR_ZOOM_PRESETS, defaults.rearZoomPresets),
            frontZoomPresets = presets(PrefKeys.FRONT_ZOOM_PRESETS, defaults.frontZoomPresets),
            stabilization = StabilizationMode.fromName(this[PrefKeys.STABILIZATION]),
            mirrorFrontCamera = this[PrefKeys.MIRROR_FRONT] ?: false,
        ).normalized()
    }

    /** Atomic edit so a fast slider change cannot overwrite a simultaneous preset edit. */
    suspend fun updateCameraControls(update: (CameraControlSettings) -> CameraControlSettings) {
        dataStore.edit { prefs ->
            val value = update(prefs.cameraControls()).normalized()
            prefs[PrefKeys.ZOOM_SPEED] = value.zoomSpeed
            prefs[PrefKeys.REAR_ZOOM_PRESETS] = value.rearZoomPresets.joinToString(",")
            prefs[PrefKeys.FRONT_ZOOM_PRESETS] = value.frontZoomPresets.joinToString(",")
            prefs[PrefKeys.STABILIZATION] = value.stabilization.name
            prefs[PrefKeys.MIRROR_FRONT] = value.mirrorFrontCamera
        }
    }

    /** Save all profile fields and selection in one DataStore transaction. */
    suspend fun updateStreamProfiles(profiles: List<StreamProfile>, activeId: String?) {
        dataStore.edit { writeProfiles(it, profiles, activeId) }
    }

    fun agentSettings(includeTelemetry: Boolean): Flow<JsonObject> =
        dataStore.data.map { AgentSettingsFields.snapshot(it, includeTelemetry) }.distinctUntilChanged()

    suspend fun editAgentSettings(
        expected: String,
        changes: JsonObject,
        allowCredentials: Boolean,
        includeTelemetry: Boolean,
    ): JsonObject {
        val committed = dataStore.edit { prefs ->
            AgentSettingsFields.update(prefs, expected, changes, allowCredentials, includeTelemetry)
        }
        return AgentSettingsFields.snapshot(committed, includeTelemetry)
    }

    data class ProfileSnapshot(val profiles: List<StreamProfile>, val activeId: String?, val revision: String)

    val profileSnapshots: Flow<ProfileSnapshot> = dataStore.data.map(::profileSnapshot).distinctUntilChanged()

    suspend fun mutateStreamProfiles(
        expected: String? = null,
        transform: (ProfileSnapshot) -> Pair<List<StreamProfile>, String?>,
    ): ProfileSnapshot {
        val committed = dataStore.edit { prefs ->
            val current = profileSnapshot(prefs)
            if (expected != null) AgentRevision.check(expected, current.revision)
            val (profiles, activeId) = transform(current)
            if (profiles != current.profiles || activeId != current.activeId) writeProfiles(prefs, profiles, activeId)
        }
        return profileSnapshot(committed)
    }

    private fun profileSnapshot(prefs: Preferences): ProfileSnapshot {
        val current = readAppSettings(prefs)
        val serialized = profilesJson.encodeToString(profileSerializer, current.streamProfiles)
        val revision = AgentRevision.of("profiles", current.activeStreamId.orEmpty() + "\n" + serialized)
        return ProfileSnapshot(current.streamProfiles, current.activeStreamId, revision)
    }

    private fun writeProfiles(prefs: MutablePreferences, profiles: List<StreamProfile>, activeId: String?) {
        require(profiles.map { it.id }.distinct().size == profiles.size)
        require(activeId == null || profiles.any { it.id == activeId })
        prefs[profilesKey] = profilesJson.encodeToString(profileSerializer, profiles)
        if (activeId == null) prefs.remove(activeProfileKey) else prefs[activeProfileKey] = activeId
    }

    /** Keep existing scene/OBS/channel editors targeting the selected profile. */
    private fun androidx.datastore.preferences.core.MutablePreferences.updateActiveProfile(
        transform: (StreamProfile) -> StreamProfile,
    ) {
        val raw = this[profilesKey] ?: return
        val activeId = this[activeProfileKey] ?: return
        val profiles = profilesJson.decodeFromString<List<StreamProfile>>(raw)
        this[profilesKey] = profilesJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(StreamProfile.serializer()),
            profiles.map { if (it.id == activeId) transform(it) else it },
        )
    }

    // Update-Funktionen bleiben getrennt, das ist in Ordnung.
    // useTls: false = rtmp:// (Klartext), true = rtmps:// (RTMP über TLS).
    suspend fun updateStreamSettings(url: String, key: String, useTls: Boolean = false) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(streamUrl = url, streamKey = key, streamUseTls = useTls) }
            prefs[PrefKeys.STREAM_URL] = url
            prefs[PrefKeys.STREAM_KEY] = key
            prefs[PrefKeys.STREAM_USE_TLS] = useTls
        }
    }

    // Zweites (optionales) Stream-Ziel für Multi-Streaming.
    suspend fun updateSecondaryStreamSettings(url: String, key: String, useTls: Boolean = false) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(secondaryStreamUrl = url, secondaryStreamKey = key, secondaryStreamUseTls = useTls) }
            prefs[PrefKeys.SECONDARY_STREAM_URL] = url
            prefs[PrefKeys.SECONDARY_STREAM_KEY] = key
            prefs[PrefKeys.SECONDARY_STREAM_USE_TLS] = useTls
        }
    }

    // useTls: false = ws:// (Standard-OBS-LAN), true = wss:// (Remote mit TLS).
    // WICHTIG: immer explizit übergeben, sonst wird ein gespeichertes wss://
    // still auf ws:// zurückgesetzt.
    suspend fun updateObsSettings(host: String, port: String, password: String, useTls: Boolean = false) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(obsHost = host, obsPort = port, obsPassword = password, obsUseTls = useTls) }
            prefs[PrefKeys.OBS_HOST] = host
            prefs[PrefKeys.OBS_PORT] = port
            prefs[PrefKeys.OBS_PASSWORD] = password
            prefs[PrefKeys.OBS_USE_TLS] = useTls
        }
    }

    suspend fun updateChatSettings(
        channel: String,
        overlayEnabled: Boolean,
        youtubeChannelId: String = "",
        youtubeChatEnabled: Boolean = false,
        kickChannel: String = "",
        kickChatEnabled: Boolean = false,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_CHANNEL] = channel
            prefs[PrefKeys.CHAT_OVERLAY_ENABLED] = overlayEnabled
            prefs[PrefKeys.YOUTUBE_CHANNEL_ID] = youtubeChannelId.trim()
            prefs[PrefKeys.YOUTUBE_CHAT_ENABLED] = youtubeChatEnabled
            prefs[PrefKeys.KICK_CHANNEL] = kickChannel.trim()
            prefs[PrefKeys.KICK_CHAT_ENABLED] = kickChatEnabled
        }
    }

    /** Twitch-Kanalzugang und zuletzt gesetzte Stream-Metadaten speichern. */
    suspend fun updateTwitchChannelSettings(
        channel: String,
        oauthToken: String,
        title: String,
        category: String,
    ) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(twitchChannelOauthToken = oauthToken, twitchStreamTitle = title, twitchStreamCategory = category) }
            prefs[PrefKeys.CHAT_CHANNEL] = channel.trim()
            prefs[PrefKeys.TWITCH_CHANNEL_OAUTH_TOKEN] = oauthToken
            prefs[PrefKeys.TWITCH_STREAM_TITLE] = title
            prefs[PrefKeys.TWITCH_STREAM_CATEGORY] = category
        }
    }

    suspend fun updateChatBotSettings(
        enabled: Boolean,
        apiBaseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        replyCooldownSeconds: Long,
        mentionsOnly: Boolean,
        maxRepliesPerMinute: Int,
        mode: ChatBotMode = ChatBotMode.AUTONOMOUS,
        login: String,
        oauthToken: String,
        ignoreBots: String = "",
        commandScope: ChatBotCommandScope = ChatBotCommandScope.ALL,
        commandPrefix: String = "",
        perViewerCooldownSeconds: Long = 60L,
        perViewerMaxReplies: Int = 0,
        maxRepliesPerHour: Int = 0,
        limitPreset: String = "CUSTOM",
        ownerLogins: String = "",
        ownerLlmBaseUrl: String = "",
        ownerLlmApiKey: String = "",
        ownerLlmModel: String = "",
        ownerWhisperReplies: Boolean = true,
        twitchClientId: String = "",
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_BOT_ENABLED] = enabled
            prefs[PrefKeys.CHAT_BOT_API_BASE_URL] = apiBaseUrl
            prefs[PrefKeys.CHAT_BOT_API_KEY] = apiKey
            prefs[PrefKeys.CHAT_BOT_MODEL] = model
            prefs[PrefKeys.CHAT_BOT_SYSTEM_PROMPT] = systemPrompt
            prefs[PrefKeys.CHAT_BOT_REPLY_COOLDOWN_SECONDS] = replyCooldownSeconds
            prefs[PrefKeys.CHAT_BOT_MENTIONS_ONLY] = mentionsOnly
            prefs[PrefKeys.CHAT_BOT_MAX_REPLIES_PER_MINUTE] = maxRepliesPerMinute
            prefs[PrefKeys.CHAT_BOT_MODE] = mode.name
            prefs[PrefKeys.CHAT_BOT_LOGIN] = login
            prefs[PrefKeys.CHAT_BOT_OAUTH_TOKEN] = oauthToken
            prefs[PrefKeys.CHAT_BOT_IGNORE_BOTS] = ignoreBots
            prefs[PrefKeys.CHAT_BOT_COMMAND_SCOPE] = commandScope.name
            prefs[PrefKeys.CHAT_BOT_COMMAND_PREFIX] = commandPrefix
            prefs[PrefKeys.CHAT_BOT_PER_VIEWER_COOLDOWN_SECONDS] = perViewerCooldownSeconds
            prefs[PrefKeys.CHAT_BOT_PER_VIEWER_MAX_REPLIES] = perViewerMaxReplies
            prefs[PrefKeys.CHAT_BOT_MAX_REPLIES_PER_HOUR] = maxRepliesPerHour
            prefs[PrefKeys.CHAT_BOT_LIMIT_PRESET] = limitPreset
            prefs[PrefKeys.CHAT_BOT_OWNER_LOGINS] = ownerLogins
            prefs[PrefKeys.CHAT_BOT_OWNER_LLM_BASE_URL] = ownerLlmBaseUrl
            prefs[PrefKeys.CHAT_BOT_OWNER_LLM_API_KEY] = ownerLlmApiKey
            prefs[PrefKeys.CHAT_BOT_OWNER_LLM_MODEL] = ownerLlmModel
            prefs[PrefKeys.CHAT_BOT_OWNER_WHISPER_REPLIES] = ownerWhisperReplies
            prefs[PrefKeys.CHAT_BOT_TWITCH_CLIENT_ID] = twitchClientId
        }
    }

    private data class StreamPrefs(
        val url: String,
        val key: String,
        val useTls: Boolean,
        val secondaryUrl: String,
        val secondaryKey: String,
        val secondaryUseTls: Boolean,
    )

    private data class ObsPrefs(
        val host: String,
        val port: String,
        val password: String,
        val useTls: Boolean,
    )

    private data class ChatPrefs(
        val channel: String,
        val overlayEnabled: Boolean,
        val youtubeChannelId: String,
        val youtubeChatEnabled: Boolean,
        val kickChannel: String,
        val kickChatEnabled: Boolean,
        val twitchChannelOauthToken: String,
        val twitchStreamTitle: String,
        val twitchStreamCategory: String,
    )

    private data class ChatBotPrefs(
        val enabled: Boolean,
        val apiBaseUrl: String,
        val apiKey: String,
        val model: String,
        val systemPrompt: String,
        val replyCooldownSeconds: Long,
        val mentionsOnly: Boolean,
        val maxRepliesPerMinute: Int,
        val mode: ChatBotMode,
        val login: String,
        val oauthToken: String,
        val ignoreBots: String,
        val commandScope: ChatBotCommandScope,
        val commandPrefix: String,
        val perViewerCooldownSeconds: Long,
        val perViewerMaxReplies: Int,
        val maxRepliesPerHour: Int,
        val limitPreset: String,
        val ownerLogins: String,
        val ownerLlmBaseUrl: String,
        val ownerLlmApiKey: String,
        val ownerLlmModel: String,
        val ownerWhisperReplies: Boolean,
        val twitchClientId: String,
        val profanityEnabled: Boolean,
        val profanityCategories: String,
        val profanityCustomWords: String,
        val profanityExcludedWords: String,
    )

    private data class WidgetPrefs(
        val enabled: Boolean,
        val showTime: Boolean,
        val showLocation: Boolean,
        val showSpeed: Boolean,
        val showAltitude: Boolean,
        val template: String,
        val batteryEnabled: Boolean,
        val batteryShowIcon: Boolean,
        val batteryShowPercent: Boolean,
        val batteryLowThresholdPercent: Int,
        val gridOverlayEnabled: Boolean,
        val gridOverlaySpacingDp: Int,
        val imageWidgetEnabled: Boolean,
        val imageWidgetUri: String,
        val imageWidgetSizeDp: Int,
        val imageWidgetOpacity: Float,
        val qrCodeWidgetEnabled: Boolean,
        val qrCodeWidgetContent: String,
        val qrCodeWidgetSizeDp: Int,
        val qrCodeWidgetOpacity: Float,
        val slideshowWidgetEnabled: Boolean,
        val slideshowWidgetUris: String,
        val slideshowWidgetIntervalSeconds: Int,
        val slideshowWidgetSizeDp: Int,
        val slideshowWidgetOpacity: Float,
        val pomodoroEnabled: Boolean,
        val pomodoroWorkDurationMinutes: Int,
        val pomodoroBreakDurationMinutes: Int,
        val replayAudioMode: ReplayAudioMode,
        val cameraMode: CameraMode,
        val encoderPreset: EncoderPreset,
        val encoderCodecPreference: VideoCodecPreference,
        val encoderAutoFallback: Boolean,
        val adaptiveBitrateEnabled: Boolean,
        val streamPowerMode: StreamingPowerMode,
        val subtitlesEnabled: Boolean,
    )

    private data class ThemePrefs(
        val orientation: AppOrientation,
        val mode: ThemeMode,
        val accent: AccentColor,
        val uiMode: UiMode,
    )

    /** Datenschutz-Flow: Sentry-Opt-out + Remote-Control-Autostart (Kill-Switch). */
    private data class PrivacyPrefs(
        val sentryEnabled: Boolean,
        val remoteControlEnabled: Boolean,
    )

    private data class EmotePrefs(
        val bttvEnabled: Boolean,
        val ffzEnabled: Boolean,
        val sevenTvEnabled: Boolean,
        val chatOverlayHideDeleted: Boolean,
        val chatOverlayAnimateNewMessages: Boolean,
        val chatOverlayHypeTrainEnabled: Boolean,
        val chatOverlayWidthDp: Int,
        val chatOverlayHeightDp: Int,
        val chatOverlayBackgroundAlpha: Float,
        val chatOverlayFontSizeSp: Int,
        val chatOverlayShowTimestamp: Boolean,
        val chatOverlayUsernameColorHex: String,
        val chatOverlayTextColorHex: String,
        val chatOverlayBackgroundColorHex: String,
        val chatOverlayPosition: ChatOverlayPosition,
    )

    /** Sentry-Opt-out speichern (false = keine Fehlerberichte senden). */
    suspend fun updateSentryEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.SENTRY_ENABLED] = enabled
        }
    }

    /** Remote-Control-Autostart speichern (false = Kill-Switch, kein Server-Bind beim Start). */
    suspend fun updateRemoteControlEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.REMOTE_CONTROL_ENABLED] = enabled
        }
    }

    /** Audio-Konfiguration der Replay-Aufnahme speichern. */
    suspend fun updateReplayAudioMode(mode: ReplayAudioMode) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(replayAudioMode = mode) }
            prefs[PrefKeys.REPLAY_AUDIO_MODE] = mode.name
        }
    }

    suspend fun updateCameraMode(mode: CameraMode) {
        dataStore.edit { it[PrefKeys.CAMERA_MODE] = mode.name }
    }

    /** Encoder-Preset (Aufloesung/FPS) speichern. */
    suspend fun updateEncoderPreset(preset: EncoderPreset) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(encoderPreset = preset) }
            prefs[PrefKeys.ENCODER_PRESET] = preset.name
        }
    }

    /** Bevorzugten Video-Codec speichern. */
    suspend fun updateEncoderCodecPreference(preference: VideoCodecPreference) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(videoCodecPreference = preference) }
            prefs[PrefKeys.ENCODER_CODEC_PREFERENCE] = preference.name
        }
    }

    /** HEVC-Fallback-Kette ein-/ausschalten. */
    suspend fun updateEncoderAutoFallback(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(encoderAutoFallback = enabled) }
            prefs[PrefKeys.ENCODER_AUTO_FALLBACK] = enabled
        }
    }

    /** Adaptive Bitrate (dynamische Zielbitrate) ein-/ausschalten. */
    suspend fun updateAdaptiveBitrateEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(adaptiveBitrateEnabled = enabled) }
            prefs[PrefKeys.ADAPTIVE_BITRATE_ENABLED] = enabled
        }
    }

    /** Battery/thermal streaming profile (#589) speichern. */
    suspend fun updateStreamPowerMode(mode: StreamingPowerMode) {
        dataStore.edit { prefs ->
            prefs.updateActiveProfile { it.copy(streamPowerMode = mode) }
            prefs[PrefKeys.STREAM_POWER_MODE] = mode.name
        }
    }

    /** Untertitel-Overlay (Speech-to-Text) aktivieren/deaktivieren. */
    suspend fun updateSubtitlesEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.SUBTITLES_ENABLED] = enabled
        }
    }

    /** Only an explicit Appearance selection changes the fixed streaming-screen orientation. */
    suspend fun updateAppOrientation(orientation: AppOrientation) {
        dataStore.edit { prefs -> prefs[PrefKeys.APP_ORIENTATION] = orientation.name }
    }

    /** Darstellung speichern: Design-Modus + Akzentfarbe. */
    suspend fun updateThemeSettings(themeMode: ThemeMode, accentColor: AccentColor) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.THEME_MODE] = themeMode.name
            prefs[PrefKeys.THEME_ACCENT] = accentColor.name
        }
    }

    /** Bedienmodus der App-Oberfläche speichern. */
    suspend fun updateUiMode(mode: UiMode) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.UI_MODE] = mode.name
        }
    }

    /** Text-/Info-Widget-Einstellungen speichern. */
    suspend fun updateWidgetSettings(
        enabled: Boolean,
        showTime: Boolean,
        showLocation: Boolean,
        showSpeed: Boolean,
        showAltitude: Boolean,
        template: String = "",
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.WIDGET_ENABLED] = enabled
            prefs[PrefKeys.WIDGET_SHOW_TIME] = showTime
            prefs[PrefKeys.WIDGET_SHOW_LOCATION] = showLocation
            prefs[PrefKeys.WIDGET_SHOW_SPEED] = showSpeed
            prefs[PrefKeys.WIDGET_SHOW_ALTITUDE] = showAltitude
            prefs[PrefKeys.WIDGET_TEMPLATE] = template
        }
    }

    /** Nur das Widget-Template aktualisieren. */
    suspend fun updateWidgetTemplate(template: String) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.WIDGET_TEMPLATE] = template
        }
    }

    /** Akku-Anzeige-Widget-Einstellungen speichern. */
    suspend fun updateBatterySettings(
        enabled: Boolean,
        showIcon: Boolean,
        showPercent: Boolean,
        lowThresholdPercent: Int,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.BATTERY_ENABLED] = enabled
            prefs[PrefKeys.BATTERY_SHOW_ICON] = showIcon
            prefs[PrefKeys.BATTERY_SHOW_PERCENT] = showPercent
            prefs[PrefKeys.BATTERY_LOW_THRESHOLD] = lowThresholdPercent.coerceIn(5, 50)
        }
    }

    /** Grid-Overlay-Einstellungen speichern. */
    suspend fun updateGridOverlaySettings(
        enabled: Boolean,
        spacingDp: Int,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.GRID_OVERLAY_ENABLED] = enabled
            prefs[PrefKeys.GRID_OVERLAY_SPACING_DP] = spacingDp.coerceIn(10, 100)
        }
    }

    /** Bild-Widget-Einstellungen speichern. */
    suspend fun updateImageWidgetSettings(
        enabled: Boolean,
        uri: String,
        sizeDp: Int,
        opacity: Float,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.IMAGE_WIDGET_ENABLED] = enabled
            prefs[PrefKeys.IMAGE_WIDGET_URI] = uri
            prefs[PrefKeys.IMAGE_WIDGET_SIZE_DP] = sizeDp.coerceIn(20, 400)
            prefs[PrefKeys.IMAGE_WIDGET_OPACITY] = opacity.coerceIn(0f, 1f)
        }
    }

    /** QR-Code-Widget-Einstellungen speichern. */
    suspend fun updateQrCodeWidgetSettings(
        enabled: Boolean,
        content: String,
        sizeDp: Int,
        opacity: Float,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.QR_CODE_WIDGET_ENABLED] = enabled
            prefs[PrefKeys.QR_CODE_WIDGET_CONTENT] = content.trim().take(2048)
            prefs[PrefKeys.QR_CODE_WIDGET_SIZE_DP] = sizeDp.coerceIn(120, 600)
            prefs[PrefKeys.QR_CODE_WIDGET_OPACITY] = opacity.coerceIn(0f, 1f)
        }
    }

    /** Slideshow-Widget-Einstellungen speichern. */
    suspend fun updateSlideshowWidgetSettings(
        enabled: Boolean,
        uris: String,
        intervalSeconds: Int,
        sizeDp: Int,
        opacity: Float,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.SLIDESHOW_WIDGET_ENABLED] = enabled
            prefs[PrefKeys.SLIDESHOW_WIDGET_URIS] = uris.trim().take(16_384)
            prefs[PrefKeys.SLIDESHOW_WIDGET_INTERVAL_SECONDS] = intervalSeconds.coerceIn(5, 3600)
            prefs[PrefKeys.SLIDESHOW_WIDGET_SIZE_DP] = sizeDp.coerceIn(120, 600)
            prefs[PrefKeys.SLIDESHOW_WIDGET_OPACITY] = opacity.coerceIn(0f, 1f)
        }
    }

    /** Pomodoro-Timer-Einstellungen speichern (In-App-Timer, PARITY-Zeile 143). */
    suspend fun updatePomodoroSettings(
        enabled: Boolean,
        workDurationMinutes: Int,
        breakDurationMinutes: Int,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.POMODORO_ENABLED] = enabled
            prefs[PrefKeys.POMODORO_WORK_DURATION] = workDurationMinutes.coerceIn(1, 120)
            prefs[PrefKeys.POMODORO_BREAK_DURATION] = breakDurationMinutes.coerceIn(1, 60)
        }
    }

    /** Vorhaltezeit der täglichen Log-Rotation speichern (1–30 Tage, Default 7). */
    suspend fun updateLogsRetentionDays(days: Int) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.LOGS_RETENTION_DAYS] = days.coerceIn(1, 30)
        }
    }

    /** Third-Party-Emote-Quellen (BTTV/FFZ/7TV) speichern. */
    suspend fun updateEmoteSettings(
        bttvEnabled: Boolean,
        ffzEnabled: Boolean,
        sevenTvEnabled: Boolean,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.EMOTES_BTTV_ENABLED] = bttvEnabled
            prefs[PrefKeys.EMOTES_FFZ_ENABLED] = ffzEnabled
            prefs[PrefKeys.EMOTES_7TV_ENABLED] = sevenTvEnabled
        }
    }

    /** Gelöschte Nachrichten im Chat-Overlay ausblenden. */
    suspend fun updateChatOverlayHideDeleted(hideDeleted: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_OVERLAY_HIDE_DELETED] = hideDeleted
        }
    }

    /** Fade-In-Animation für neue Nachrichten im Chat-Overlay. */
    suspend fun updateChatOverlayAnimateNewMessages(animate: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_OVERLAY_ANIMATE_NEW_MESSAGES] = animate
        }
    }

    /** Hype-Train-Banner im Chat-Overlay ein-/ausschalten. */
    suspend fun updateChatOverlayHypeTrainEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_OVERLAY_HYPE_TRAIN_ENABLED] = enabled
        }
    }

    /** Chat-Overlay-Layout-Einstellungen speichern. */
    suspend fun updateChatOverlayLayout(
        widthDp: Int,
        heightDp: Int,
        backgroundAlpha: Float,
        fontSizeSp: Int,
        showTimestamp: Boolean,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_OVERLAY_WIDTH_DP] = widthDp.coerceIn(100, 400)
            prefs[PrefKeys.CHAT_OVERLAY_HEIGHT_DP] = heightDp.coerceIn(100, 600)
            prefs[PrefKeys.CHAT_OVERLAY_BACKGROUND_ALPHA] = backgroundAlpha.coerceIn(0f, 1f)
            prefs[PrefKeys.CHAT_OVERLAY_FONT_SIZE_SP] = fontSizeSp.coerceIn(8, 20)
            prefs[PrefKeys.CHAT_OVERLAY_SHOW_TIMESTAMP] = showTimestamp
        }
    }

    /** Chat-Overlay-Farben speichern. */
    suspend fun updateChatOverlayColors(
        usernameColorHex: String,
        textColorHex: String,
        backgroundColorHex: String,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_OVERLAY_USERNAME_COLOR_HEX] = usernameColorHex.takeIf { it.startsWith("#") && it.length == 7 } ?: "#B39DDB"
            prefs[PrefKeys.CHAT_OVERLAY_TEXT_COLOR_HEX] = textColorHex.takeIf { it.startsWith("#") && it.length == 7 } ?: "#FFFFFF"
            prefs[PrefKeys.CHAT_OVERLAY_BACKGROUND_COLOR_HEX] = backgroundColorHex.takeIf { it.startsWith("#") && it.length == 7 } ?: "#000000"
        }
    }

    /** Chat-Overlay-Position speichern. */
    suspend fun updateChatOverlayPosition(position: ChatOverlayPosition) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_OVERLAY_POSITION] = position.name
        }
    }

    /** Chat-Bot Obszönitätsfilter-Einstellungen speichern. */
    suspend fun updateProfanitySettings(
        profanityEnabled: Boolean,
        profanityCategories: String,
        profanityCustomWords: String,
        profanityExcludedWords: String,
    ) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.CHAT_BOT_PROFANITY_ENABLED] = profanityEnabled
            prefs[PrefKeys.CHAT_BOT_PROFANITY_CATEGORIES] = profanityCategories
            prefs[PrefKeys.CHAT_BOT_PROFANITY_CUSTOM_WORDS] = profanityCustomWords
            prefs[PrefKeys.CHAT_BOT_PROFANITY_EXCLUDED_WORDS] = profanityExcludedWords
        }
    }
}
