package com.vivid.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

/**
 * Persistenz der App-Einstellungen.
 *
 * Drei Tests (lokale Overlays, Kamera-Steuerung, Ausrichtung) schreiben
 * mehrfach in denselben Store und laufen deshalb über den flüchtigen
 * [InMemoryPreferencesDataStore]: DataStore 1.3.0 kann unter Windows nicht über
 * eine vorhandene Zieldatei umbenennen (Begründung im Klassenkopf dort). Alle
 * anderen Tests behalten den Datei-Store, weil sie nur einmal schreiben.
 */
class SettingsRepositoryTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `local overlay toggles survive reload and stream profile changes independently`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repository = SettingsRepository(store)
        assertEquals(LocalOverlaySettings(), repository.appSettingsFlow.first().localOverlays)
        repository.updateLocalOverlays { it.copy(showZoom = false) }
        repository.updateLocalOverlays { it.copy(showDuration = false) }
        repository.updateLocalOverlays { it.copy(showScenes = false) }
        repository.updateLocalOverlays { it.copy(showBitrate = false) }
        val profiles = listOf(StreamProfile("one", "One"), StreamProfile("two", "Two"))
        repository.updateStreamProfiles(profiles, "one")
        repository.updateStreamProfiles(profiles, "two")
        val restored = SettingsRepository(store).appSettingsFlow.first()
        assertEquals(LocalOverlaySettings(showZoom = false, showDuration = false, showScenes = false, showBitrate = false), restored.localOverlays)
        assertEquals("two", restored.activeStreamId)
        repository.updateLocalOverlays { it.copy(showFps = false) }
        assertEquals(LocalOverlaySettings(false, false, false, false, false), repository.appSettingsFlow.first().localOverlays)
    }

    @Test
    fun `camera controls persist independently of profiles including empty lists and preset order`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repository = SettingsRepository(store)
        assertEquals(CameraControlSettings(), repository.appSettingsFlow.first().cameraControls)
        assertEquals(listOf(1f, 1.5f, 2f), repository.appSettingsFlow.first().cameraControls.rearZoomPresets)
        repository.updateCameraControls {
            it.copy(
                zoomSpeed = 2.3f,
                rearZoomPresets = listOf(2f, 0.5f, 1.5f),
                frontZoomPresets = emptyList(),
                stabilization = StabilizationMode.CINEMATIC,
                mirrorFrontCamera = true,
            )
        }
        repository.updateStreamSettings("rtmp://test/live", "key")
        val controls = SettingsRepository(store).appSettingsFlow.first().cameraControls
        assertEquals(2.3f, controls.zoomSpeed)
        assertEquals(listOf(2f, 0.5f, 1.5f), controls.rearZoomPresets)
        assertEquals(emptyList<Float>(), controls.frontZoomPresets)
        assertEquals(StabilizationMode.CINEMATIC, controls.stabilization)
        assertTrue(controls.mirrorFrontCamera)
        repository.updateCameraControls {
            it.copy(
                zoomSpeed = Float.NaN,
                frontZoomPresets = listOf(1f, 1f, Float.POSITIVE_INFINITY, -1f),
            )
        }
        val normalized = repository.appSettingsFlow.first().cameraControls
        assertEquals(5.0f, normalized.zoomSpeed)
        assertEquals(listOf(1f), normalized.frontZoomPresets)
        assertEquals(controls.rearZoomPresets, normalized.rearZoomPresets)
    }

    @Test
    fun `appSettingsFlow should return saved values`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Arrange
        val testUrl = "rtmp://test.url/live"
        val testKey = "test_key_123"

        // Act
        repository.updateStreamSettings(testUrl, testKey)
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(testUrl, settings.streamUrl)
        assertEquals(testKey, settings.streamKey)
    }

    @Test
    fun `camera mode roundtrip survives a repository instance change`() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "camera_mode.preferences_pb") },
        )
        SettingsRepository(store).updateCameraMode(CameraMode.EXPERIMENTAL_60_FPS)
        assertEquals(CameraMode.EXPERIMENTAL_60_FPS, SettingsRepository(store).appSettingsFlow.first().cameraMode)
    }

    @Test
    fun `unknown camera mode is standard`() = runTest {
        val store = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "unknown_camera_mode.preferences_pb") },
        )
        store.edit { it[stringPreferencesKey("camera_mode")] = "future" }
        assertEquals(CameraMode.STANDARD, SettingsRepository(store).appSettingsFlow.first().cameraMode)
    }

    @Test
    fun `ui mode defaults to easy`() = runTest {
        val repository = SettingsRepository(InMemoryPreferencesDataStore())
        assertEquals(UiMode.EASY, repository.appSettingsFlow.first().uiMode)
    }

    @Test
    fun `ui mode roundtrip survives a repository instance change`() = runTest {
        val store = InMemoryPreferencesDataStore()
        SettingsRepository(store).updateUiMode(UiMode.STUDIO)
        assertEquals(UiMode.STUDIO, SettingsRepository(store).appSettingsFlow.first().uiMode)
    }

    @Test
    fun `unknown ui mode is easy`() = runTest {
        val store = InMemoryPreferencesDataStore()
        store.edit { it[stringPreferencesKey("ui_mode")] = "future" }
        assertEquals(UiMode.EASY, SettingsRepository(store).appSettingsFlow.first().uiMode)
    }

    // Drei kleine Tests statt einem mit drei Edits: Der DataStore-Actor hat
    // unter Windows bei mehreren aufeinanderfolgenden Edits auf derselben
    // Instanz eine Rename-Race (tmp → final), das Hausmuster ist ein Edit
    // pro DataStore-Instanz.
    @Test
    fun `encoderPreset roundtrip`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_encoder_preset.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)
        repository.updateEncoderPreset(EncoderPreset.S_4K60)
        assertEquals(EncoderPreset.S_4K60, repository.appSettingsFlow.first().encoderPreset)
    }

    @Test
    fun `encoderCodecPreference roundtrip`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_encoder_codec.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)
        repository.updateEncoderCodecPreference(VideoCodecPreference.H265)
        assertEquals(VideoCodecPreference.H265, repository.appSettingsFlow.first().videoCodecPreference)
    }

    @Test
    fun `encoderAutoFallback roundtrip`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_encoder_fallback.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)
        repository.updateEncoderAutoFallback(false)
        assertFalse(repository.appSettingsFlow.first().encoderAutoFallback)
    }

    @Test
    fun `adaptiveBitrateEnabled roundtrip`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_adaptive_bitrate.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)
        repository.updateAdaptiveBitrateEnabled(true)
        assertTrue(repository.appSettingsFlow.first().adaptiveBitrateEnabled)
    }

    @Test
    fun `streamPowerMode defaults to AUTO and roundtrips in legacy settings`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repository = SettingsRepository(store)
        assertEquals(StreamingPowerMode.AUTO, repository.appSettingsFlow.first().streamPowerMode)
        repository.updateStreamPowerMode(StreamingPowerMode.SAVER)
        assertEquals(StreamingPowerMode.SAVER, repository.appSettingsFlow.first().streamPowerMode)
    }

    @Test
    fun `streamPowerMode persists per stream profile and updates the active profile`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repository = SettingsRepository(store)
        val profiles = listOf(
            StreamProfile("one", "One", streamPowerMode = StreamingPowerMode.BALANCED),
            StreamProfile("two", "Two"),
        )
        repository.updateStreamProfiles(profiles, "one")
        assertEquals(StreamingPowerMode.BALANCED, repository.appSettingsFlow.first().streamPowerMode)
        repository.updateStreamPowerMode(StreamingPowerMode.SAVER)
        val settings = repository.appSettingsFlow.first()
        assertEquals(StreamingPowerMode.SAVER, settings.streamPowerMode)
        assertEquals(StreamingPowerMode.SAVER, settings.streamProfiles.first { it.id == "one" }.streamPowerMode)
        assertEquals(StreamingPowerMode.AUTO, settings.streamProfiles.first { it.id == "two" }.streamPowerMode)
    }

    @Test
    fun `appSettingsFlow should return default values if nothing is saved`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals("", settings.streamUrl)
        assertEquals("localhost", settings.obsHost)
    }

    @Test
    fun `appSettingsFlow should default streamUseTls to false (plain rtmp)`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_stream_tls_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(false, settings.streamUseTls)
    }

    @Test
    fun `appSettingsFlow should return the saved stream tls flag`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_stream_tls.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        repository.updateStreamSettings("rtmp://live.example/app", "key-1", useTls = true)
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(true, settings.streamUseTls)
        assertEquals("rtmp://live.example/app", settings.streamUrl)
        assertEquals("key-1", settings.streamKey)
    }

    @Test
    fun `appSettingsFlow should return saved obs settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_obs.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        repository.updateObsSettings("192.168.1.100", "4456", "obs-secret")
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals("192.168.1.100", settings.obsHost)
        assertEquals("4456", settings.obsPort)
        assertEquals("obs-secret", settings.obsPassword)
    }

    @Test
    fun `appSettingsFlow should default obsUseTls to false (plain ws)`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_tls_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(false, settings.obsUseTls)
    }

    @Test
    fun `appSettingsFlow should default secondary stream settings to empty (disabled)`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_secondary_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals("", settings.secondaryStreamUrl)
        assertEquals("", settings.secondaryStreamKey)
        assertEquals(false, settings.secondaryStreamUseTls)
    }

    @Test
    fun `appSettingsFlow should return the saved secondary stream settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_secondary.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        repository.updateSecondaryStreamSettings("rtmp://secondary.example/app", "key-2", useTls = true)
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals("rtmp://secondary.example/app", settings.secondaryStreamUrl)
        assertEquals("key-2", settings.secondaryStreamKey)
        assertEquals(true, settings.secondaryStreamUseTls)
        // Das primäre Ziel bleibt unberührt.
        assertEquals("", settings.streamUrl)
    }

    @Test
    fun `appSettingsFlow should keep secondary settings untouched when updating the primary`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_secondary_independent.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateStreamSettings("rtmp://primary.example/app", "key-1")
        val settings = repository.appSettingsFlow.first()

        assertEquals("rtmp://primary.example/app", settings.streamUrl)
        assertEquals("", settings.secondaryStreamUrl)
        assertEquals("", settings.secondaryStreamKey)
        assertEquals(false, settings.secondaryStreamUseTls)
    }

    @Test
    fun `appSettingsFlow should return the saved obs tls flag`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_tls.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        repository.updateObsSettings("192.168.1.100", "4455", "obs-secret", useTls = true)
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(true, settings.obsUseTls)
    }

    @Test
    fun `appSettingsFlow should default chat settings to disabled and empty`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_chat_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals("", settings.chatChannel)
        assertEquals(false, settings.chatOverlayEnabled)
    }

    @Test
    fun `appSettingsFlow should return the saved chat settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_chat.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        repository.updateChatSettings(
            channel = "meinKanal",
            overlayEnabled = true,
            youtubeChannelId = " UCme123 ",
            youtubeChatEnabled = true,
            kickChannel = " Thoser666 ",
            kickChatEnabled = true,
        )
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals("meinKanal", settings.chatChannel)
        assertEquals(true, settings.chatOverlayEnabled)
        // YouTube-Chat (P1): ID wird getrimmt gespeichert.
        assertEquals("UCme123", settings.youtubeChannelId)
        assertEquals(true, settings.youtubeChatEnabled)
        assertEquals("Thoser666", settings.kickChannel)
        assertEquals(true, settings.kickChatEnabled)
        // Andere Bereiche bleiben unberührt.
        assertEquals("", settings.streamUrl)
        assertEquals("localhost", settings.obsHost)
    }

    @Test
    fun `appSettingsFlow should keep chat and stream settings independent`() = runTest {
        // Chat-Daten: Das Schreiben darf die Stream-Einstellungen nicht anfassen.
        val chatDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_chat_chat.preferences_pb") },
        )
        val chatRepository = SettingsRepository(chatDataStore)
        chatRepository.updateChatSettings(channel = "meinKanal", overlayEnabled = true)
        val afterChat = chatRepository.appSettingsFlow.first()

        assertEquals("meinKanal", afterChat.chatChannel)
        assertEquals(true, afterChat.chatOverlayEnabled)
        assertEquals("", afterChat.streamUrl)

        // Stream-Daten: Das Schreiben darf die Chat-Einstellungen nicht anfassen.
        val streamDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_chat_stream.preferences_pb") },
        )
        val streamRepository = SettingsRepository(streamDataStore)
        streamRepository.updateStreamSettings("rtmp://primary.example/app", "key-1")
        val afterStream = streamRepository.appSettingsFlow.first()

        assertEquals("rtmp://primary.example/app", afterStream.streamUrl)
        assertEquals("", afterStream.chatChannel)
        assertEquals(false, afterStream.chatOverlayEnabled)
    }

    @Test
    fun `appSettingsFlow should default chat bot settings to disabled with sensible defaults`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_bot_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(false, settings.chatBotEnabled)
        assertEquals("https://api.openai.com", settings.chatBotApiBaseUrl)
        assertEquals("", settings.chatBotApiKey)
        assertEquals("gpt-4o-mini", settings.chatBotModel)
        assertEquals(true, settings.chatBotMentionsOnly)
        assertEquals(8L, settings.chatBotReplyCooldownSeconds)
        assertEquals(10, settings.chatBotMaxRepliesPerMinute)
        assertEquals(ChatBotMode.AUTONOMOUS, settings.chatBotMode)
        assertEquals("", settings.chatBotLogin)
        assertEquals("", settings.chatBotOauthToken)
        assertEquals("", settings.chatBotIgnoreBots)
        assertEquals(ChatBotCommandScope.ALL, settings.chatBotCommandScope)
        assertEquals("", settings.chatBotCommandPrefix)
        assertEquals(60L, settings.chatBotPerViewerCooldownSeconds)
        assertEquals(0, settings.chatBotPerViewerMaxReplies)
        assertEquals(0, settings.chatBotMaxRepliesPerHour)
        assertEquals("CUSTOM", settings.chatBotLimitPreset)
        assertEquals("", settings.chatBotOwnerLogins)
        assertEquals("", settings.chatBotOwnerLlmBaseUrl)
        assertEquals("", settings.chatBotOwnerLlmApiKey)
        assertEquals("", settings.chatBotOwnerLlmModel)
        assertEquals(true, settings.chatBotOwnerWhisperReplies)
        assertEquals("", settings.chatBotTwitchClientId)
    }

    @Test
    fun `appSettingsFlow should return the saved chat bot settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_bot.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        // Act
        repository.updateChatBotSettings(
            enabled = true,
            apiBaseUrl = "https://llm.example",
            apiKey = "my-secret-key",
            model = "my-model",
            systemPrompt = "Du bist mein Bot.",
            replyCooldownSeconds = 5,
            mentionsOnly = false,
            maxRepliesPerMinute = 20,
            mode = ChatBotMode.COMMAND,
            login = "vividbot",
            oauthToken = "oauth:tok123",
            ignoreBots = "rivuletbot, otherbot",
            commandScope = ChatBotCommandScope.PREFIX,
            commandPrefix = "v",
            perViewerCooldownSeconds = 120,
            perViewerMaxReplies = 5,
            maxRepliesPerHour = 100,
            limitPreset = "STRICT",
            ownerLogins = "streamer2, zweitkonto",
            ownerLlmBaseUrl = "https://owner.example",
            ownerLlmApiKey = "owner-key",
            ownerLlmModel = "claude-4",
            ownerWhisperReplies = false,
            twitchClientId = "client-123",
        )
        val settings = repository.appSettingsFlow.first()

        // Assert
        assertEquals(true, settings.chatBotEnabled)
        assertEquals("https://llm.example", settings.chatBotApiBaseUrl)
        assertEquals("my-secret-key", settings.chatBotApiKey)
        assertEquals("my-model", settings.chatBotModel)
        assertEquals("Du bist mein Bot.", settings.chatBotSystemPrompt)
        assertEquals(5L, settings.chatBotReplyCooldownSeconds)
        assertEquals(false, settings.chatBotMentionsOnly)
        assertEquals(20, settings.chatBotMaxRepliesPerMinute)
        assertEquals(ChatBotMode.COMMAND, settings.chatBotMode)
        assertEquals("vividbot", settings.chatBotLogin)
        assertEquals("oauth:tok123", settings.chatBotOauthToken)
        assertEquals("rivuletbot, otherbot", settings.chatBotIgnoreBots)
        assertEquals(ChatBotCommandScope.PREFIX, settings.chatBotCommandScope)
        assertEquals("v", settings.chatBotCommandPrefix)
        assertEquals(120L, settings.chatBotPerViewerCooldownSeconds)
        assertEquals(5, settings.chatBotPerViewerMaxReplies)
        assertEquals(100, settings.chatBotMaxRepliesPerHour)
        assertEquals("STRICT", settings.chatBotLimitPreset)
        assertEquals("streamer2, zweitkonto", settings.chatBotOwnerLogins)
        assertEquals("https://owner.example", settings.chatBotOwnerLlmBaseUrl)
        assertEquals("owner-key", settings.chatBotOwnerLlmApiKey)
        assertEquals("claude-4", settings.chatBotOwnerLlmModel)
        assertEquals(false, settings.chatBotOwnerWhisperReplies)
        assertEquals("client-123", settings.chatBotTwitchClientId)
        // Andere Bereiche bleiben unberührt.
        assertEquals("", settings.chatChannel)
        assertEquals("localhost", settings.obsHost)
    }

    @Test
    fun `appSettingsFlow should keep chat bot and chat overlay settings independent`() = runTest {
        val botDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_bot_indep.preferences_pb") },
        )
        val botRepository = SettingsRepository(botDataStore)
        botRepository.updateChatBotSettings(
            enabled = true,
            apiBaseUrl = "https://llm.example",
            apiKey = "key",
            model = "model",
            systemPrompt = "",
            replyCooldownSeconds = 8,
            mentionsOnly = true,
            maxRepliesPerMinute = 10,
            login = "vividbot",
            oauthToken = "token",
        )
        val afterBot = botRepository.appSettingsFlow.first()

        assertEquals(true, afterBot.chatBotEnabled)
        assertEquals("", afterBot.chatChannel)
        assertEquals(false, afterBot.chatOverlayEnabled)

        // Chat-Overlay: Das Schreiben darf die Bot-Einstellungen nicht anfassen.
        val overlayDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_bot_overlay.preferences_pb") },
        )
        val overlayRepository = SettingsRepository(overlayDataStore)
        overlayRepository.updateChatSettings(channel = "meinKanal", overlayEnabled = true)
        val afterOverlay = overlayRepository.appSettingsFlow.first()

        assertEquals("meinKanal", afterOverlay.chatChannel)
        assertEquals(true, afterOverlay.chatOverlayEnabled)
        assertEquals(false, afterOverlay.chatBotEnabled)
        assertEquals("", afterOverlay.chatBotOauthToken)
    }

    @Test
    fun `appSettingsFlow should default widget settings to disabled with all fields visible`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_widget_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        val settings = repository.appSettingsFlow.first()

        assertEquals(false, settings.widgetEnabled)
        assertEquals(true, settings.widgetShowTime)
        assertEquals(true, settings.widgetShowLocation)
        assertEquals(true, settings.widgetShowSpeed)
    }

    @Test
    fun `appSettingsFlow should return the saved qr code widget settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_qr_code_widget.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateQrCodeWidgetSettings(
            enabled = true,
            content = "  https://example.com/donate  ",
            sizeDp = 720,
            opacity = 1.2f,
        )
        val settings = repository.appSettingsFlow.first()

        assertEquals(true, settings.qrCodeWidgetEnabled)
        assertEquals("https://example.com/donate", settings.qrCodeWidgetContent)
        assertEquals(600, settings.qrCodeWidgetSizeDp)
        assertEquals(1.0f, settings.qrCodeWidgetOpacity)
    }

    @Test
    fun `appSettingsFlow should default sentry reporting to enabled`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_sentry_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        val settings = repository.appSettingsFlow.first()

        assertEquals(true, settings.sentryEnabled)
    }

    @Test
    fun `appSettingsFlow should return the saved sentry enabled flag`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_sentry.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateSentryEnabled(false)
        val settings = repository.appSettingsFlow.first()

        assertEquals(false, settings.sentryEnabled)
    }

    @Test
    fun `appSettingsFlow should keep sentry setting independent of widget settings`() = runTest {
        // Sentry-Schreiben darf die Widget-Einstellungen nicht anfassen.
        val sentryDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_sentry_indep.preferences_pb") },
        )
        val sentryRepository = SettingsRepository(sentryDataStore)
        sentryRepository.updateSentryEnabled(false)
        val afterSentry = sentryRepository.appSettingsFlow.first()

        assertEquals(false, afterSentry.sentryEnabled)
        assertEquals(false, afterSentry.widgetEnabled)

        // Widget-Schreiben darf die Sentry-Einstellung nicht anfassen.
        val widgetDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_sentry_widget.preferences_pb") },
        )
        val widgetRepository = SettingsRepository(widgetDataStore)
        widgetRepository.updateWidgetSettings(
            enabled = true,
            showTime = true,
            showLocation = true,
            showSpeed = true,
            showAltitude = true,
        )
        val afterWidget = widgetRepository.appSettingsFlow.first()

        assertEquals(true, afterWidget.widgetEnabled)
        assertEquals(true, afterWidget.sentryEnabled)
    }

    @Test
    fun `appSettingsFlow should return the saved widget settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_widget.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateWidgetSettings(
            enabled = true,
            showTime = false,
            showLocation = true,
            showSpeed = false,
            showAltitude = false,
        )
        val settings = repository.appSettingsFlow.first()

        assertEquals(true, settings.widgetEnabled)
        assertEquals(false, settings.widgetShowTime)
        assertEquals(true, settings.widgetShowLocation)
        assertEquals(false, settings.widgetShowSpeed)
    }

    @Test
    fun `app orientation defaults safely and survives repository recreation`() = runTest {
        val store = InMemoryPreferencesDataStore()
        val repository = SettingsRepository(store)
        assertEquals(AppOrientation.PORTRAIT, repository.appSettingsFlow.first().appOrientation)
        repository.updateThemeSettings(ThemeMode.AMOLED, AccentColor.ROSE_PINK)
        for (orientation in listOf(AppOrientation.LANDSCAPE, AppOrientation.PORTRAIT)) {
            repository.updateAppOrientation(orientation)
            val restored = SettingsRepository(store).appSettingsFlow.first()
            assertEquals(orientation, restored.appOrientation)
            assertEquals(ThemeMode.AMOLED, restored.themeMode)
            assertEquals(AccentColor.ROSE_PINK, restored.themeAccent)
        }
        store.edit { it[stringPreferencesKey("app_orientation")] = "SENSOR" }
        assertEquals(AppOrientation.PORTRAIT, repository.appSettingsFlow.first().appOrientation)
    }

    @Test
    fun `appSettingsFlow should default theme to SYSTEM and Vivid Green`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_theme_default.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        val settings = repository.appSettingsFlow.first()

        assertEquals(ThemeMode.SYSTEM, settings.themeMode)
        assertEquals(AccentColor.VIVID_GREEN, settings.themeAccent)
    }

    @Test
    fun `appSettingsFlow should return the saved theme settings`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_theme.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateThemeSettings(
            themeMode = ThemeMode.AMOLED,
            accentColor = AccentColor.ROSE_PINK,
        )
        val settings = repository.appSettingsFlow.first()

        assertEquals(ThemeMode.AMOLED, settings.themeMode)
        assertEquals(AccentColor.ROSE_PINK, settings.themeAccent)

        // Theme-Schreiben darf andere Einstellungen nicht anfassen.
        assertEquals(false, settings.widgetEnabled)
        assertEquals(true, settings.sentryEnabled)
    }

    @Test
    fun `appSettingsFlow should fall back to defaults for unknown theme names`() = runTest {
        // Unbekannte gespeicherte Werte (z. B. von einer neueren App-Version
        // zurückdowngraded) müssen robust auf die Defaults fallen.
        val rawDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_theme_unknown.preferences_pb") },
        )
        // Direkt ungültige Namen über die DataStore-API schreiben.
        rawDataStore.edit { prefs ->
            prefs[stringPreferencesKey("theme_mode")] = "NIGHT_MODE"
            prefs[stringPreferencesKey("theme_accent")] = "NEON_PINK"
        }

        val settings = SettingsRepository(rawDataStore).appSettingsFlow.first()

        assertEquals(ThemeMode.SYSTEM, settings.themeMode)
        assertEquals(AccentColor.VIVID_GREEN, settings.themeAccent)
    }

    @Test
    fun `appSettingsFlow should default log retention to 7 days`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_logs_default.preferences_pb") },
        )

        val settings = SettingsRepository(testDataStore).appSettingsFlow.first()

        assertEquals(7, settings.logsRetentionDays)
    }

    @Test
    fun `updateLogsRetentionDays persists the value`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_logs_update.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateLogsRetentionDays(14)
        assertEquals(14, repository.appSettingsFlow.first().logsRetentionDays)
    }

    @Test
    fun `updateLogsRetentionDays clamps values above 30`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_logs_clamp_high.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateLogsRetentionDays(99)
        assertEquals(30, repository.appSettingsFlow.first().logsRetentionDays)
    }

    @Test
    fun `updateLogsRetentionDays clamps values below 1`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_logs_clamp_low.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updateLogsRetentionDays(0)
        assertEquals(1, repository.appSettingsFlow.first().logsRetentionDays)
    }

    @Test
    fun `appSettingsFlow should default the pomodoro timer to off with 25-5 durations`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_pomodoro_default.preferences_pb") },
        )

        val settings = SettingsRepository(testDataStore).appSettingsFlow.first()

        assertEquals(false, settings.pomodoroEnabled)
        assertEquals(25, settings.pomodoroWorkDurationMinutes)
        assertEquals(5, settings.pomodoroBreakDurationMinutes)
    }

    @Test
    fun `updatePomodoroSettings persists enabled flag and durations`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_pomodoro_update.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updatePomodoroSettings(
            enabled = true,
            workDurationMinutes = 50,
            breakDurationMinutes = 10,
        )
        val settings = repository.appSettingsFlow.first()

        assertEquals(true, settings.pomodoroEnabled)
        assertEquals(50, settings.pomodoroWorkDurationMinutes)
        assertEquals(10, settings.pomodoroBreakDurationMinutes)
        // Pomodoro-Schreiben darf andere Einstellungen nicht anfassen.
        assertEquals(false, settings.widgetEnabled)
        assertEquals(true, settings.sentryEnabled)
    }

    @Test
    fun `updatePomodoroSettings clamps durations to their valid ranges`() = runTest {
        val testDataStore = PreferenceDataStoreFactory.create(
            scope = this,
            produceFile = { File(tempDir.toFile(), "test_pomodoro_clamp.preferences_pb") },
        )
        val repository = SettingsRepository(testDataStore)

        repository.updatePomodoroSettings(
            enabled = true,
            workDurationMinutes = 999,
            breakDurationMinutes = 0,
        )
        val settings = repository.appSettingsFlow.first()

        assertEquals(120, settings.pomodoroWorkDurationMinutes)
        assertEquals(1, settings.pomodoroBreakDurationMinutes)
    }
}
