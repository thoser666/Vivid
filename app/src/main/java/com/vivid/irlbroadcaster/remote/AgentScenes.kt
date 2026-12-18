package com.vivid.irlbroadcaster.remote

import com.vivid.core.data.SceneComposition
import com.vivid.core.data.SceneRepository
import com.vivid.core.data.SceneSourceType
import com.vivid.core.data.SceneVideoSource
import com.vivid.core.data.StreamScene
import com.vivid.core.data.StreamWidget
import com.vivid.core.data.WidgetConfiguration
import com.vivid.core.data.WidgetType
import com.vivid.core.data.agentEndpointOrigin
import com.vivid.core.remote.AgentParameters
import com.vivid.core.remote.AgentRevision
import com.vivid.feature.streaming.compositor.capture.SceneUsbLocator
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.util.UUID
import javax.inject.Inject

internal class AgentScenes @Inject constructor(
    private val repository: SceneRepository,
    private val media: AgentMedia,
) {
    suspend fun get(): JsonObject = view(repository.librarySnapshots.first())

    fun view(snapshot: SceneRepository.LibrarySnapshot): JsonObject = buildJsonObject {
        put("revision", snapshot.revision)
        put("activeId", snapshot.activeId?.let(::JsonPrimitive) ?: JsonNull)
        put("scenes", JsonArray(snapshot.scenes.map(::publicScene)))
        put(WIDGETS, JsonArray(snapshot.widgets.map(::publicWidget)))
    }

    suspend fun change(group: String, action: String, params: AgentParameters): JsonObject {
        val expected = params.string(EXPECTED_REVISION)
        val stored = repository.librarySnapshots.first()
        AgentRevision.check(expected, stored.revision)
        val scenes = group == "scenes"
        val ids = if (scenes) stored.scenes.map { it.id } else stored.widgets.map { it.id }
        val committed = when (action) {
            "save" -> if (scenes) saveScene(stored, params) else saveWidget(stored, params)
            "delete" -> {
                val id = params.string("id")
                if (id !in ids) notFound()
                if (scenes) repository.deleteScene(id, expected) else repository.deleteWidget(id, expected)
            }
            "reorder" -> {
                val order = params.stringList("ids")
                require(order.size == ids.size && order.toSet() == ids.toSet())
                if (scenes) repository.reorderScenes(order, expected) else repository.reorderWidgets(order, expected)
            }
            else -> error("Unknown scene library operation")
        }
        return view(committed)
    }

    private suspend fun saveScene(stored: SceneRepository.LibrarySnapshot, params: AgentParameters): SceneRepository.LibrarySnapshot {
        val id = params.optionalString("id")
        val base = if (id == null) {
            require(stored.scenes.size < 64)
            StreamScene(UUID.randomUUID().toString(), "", widgets = emptyList())
        } else {
            stored.scenes.find { it.id == id } ?: notFound()
        }
        val changes = params.obj("changes")
        require(changes.isNotEmpty() && changes.keys.all { it in sceneFields })
        val next = json.decodeFromJsonElement(
            StreamScene.serializer(),
            JsonObject(
                encodeScene(base) + changes,
            ),
        )
        require(next.name.isNotBlank() && next.name.length <= 160)
        val widgetIds = stored.widgets.mapTo(mutableSetOf()) { it.id }
        if (WIDGETS in changes) {
            val placements = requireNotNull(next.widgets)
            require(placements.size <= 64 && placements.map { it.widgetId }.toSet().size == placements.size)
            require(placements.all { it.widgetId in widgetIds && it == it.normalized() })
        }
        if ("videoSource" in changes) require(next.videoSource != SceneVideoSource.REPLAY || base.replayPath != null)
        val mapping = if (COMPOSITION in changes) {
            next.composition?.let { graph -> resolveSources(graph, base.composition, widgetIds) }
        } else {
            next.composition
        }
        return repository.saveScene(next.copy(name = next.name.trim(), composition = mapping), params.string(EXPECTED_REVISION))
    }

    private suspend fun saveWidget(stored: SceneRepository.LibrarySnapshot, params: AgentParameters): SceneRepository.LibrarySnapshot {
        val id = params.optionalString("id")
        val changes = params.obj("changes")
        require(changes.isNotEmpty() && changes.keys.all { it in widgetFields })
        val base = if (id == null) {
            require(stored.widgets.size < 64)
            StreamWidget(UUID.randomUUID().toString(), "", WidgetType.TEXT)
        } else {
            stored.widgets.find { it.id == id } ?: notFound()
        }
        val original = encodeWidget(base)
        val configChanges = changes[CONFIGURATION]?.let { it as? JsonObject ?: throw IllegalArgumentException() }
        val merged = if (configChanges == null) {
            original + changes
        } else {
            val config = mergeWidgetConfig(original.getValue(CONFIGURATION) as JsonObject, configChanges)
            original + changes + (CONFIGURATION to config)
        }
        val next = json.decodeFromJsonElement(StreamWidget.serializer(), JsonObject(merged))
        require(next.name.isNotBlank() && next.name.length <= 160)
        if (configChanges != null) validateWidgetConfig(next.configuration)
        val visibility = params.values["visibility"]?.let { params.obj("visibility") }.orEmpty().mapValues { (key, value) ->
            require(stored.scenes.any { it.id == key })
            AgentParameters(JsonObject(mapOf(ENABLED to value)), emptySet()).boolean(ENABLED)
        }
        return repository.saveWidgetWithSceneVisibility(next.copy(name = next.name.trim()), visibility, params.string(EXPECTED_REVISION))
    }

    private suspend fun resolveSources(
        graph: SceneComposition,
        original: SceneComposition?,
        widgetIds: Set<String>,
    ): SceneComposition = graph.copy(
        sources = graph.sources.map { source ->
            when (source.type) {
                SceneSourceType.WIDGET -> source.also { require(it.locator in widgetIds) }
                SceneSourceType.CAMERA, SceneSourceType.UVC -> source.also {
                    if (it.type == SceneSourceType.UVC && SceneUsbLocator.isRawLocator(it.locator)) {
                        require(SceneUsbLocator.parse(it.locator) != null)
                    } else {
                        require(it.locator.length <= 128 && it.locator.none { char -> char in "/?#@" })
                    }
                }
                SceneSourceType.SCREEN_CAPTURE -> source.also { require(it.locator.isEmpty()) }
                SceneSourceType.IMAGE, SceneSourceType.VIDEO -> {
                    val old = original?.sources?.find { it.id == source.id && it.type == source.type }
                    val locator = when {
                        source.locator == "local" && old != null -> old.locator
                        source.locator.startsWith(ASSET_PREFIX) -> media.resolve(
                            source.locator.removePrefix(ASSET_PREFIX),
                            source.type == SceneSourceType.VIDEO,
                        )
                        else -> throw IllegalArgumentException()
                    }
                    source.copy(locator = locator)
                }
            }
        },
    )

    private suspend fun mergeWidgetConfig(original: JsonObject, updates: JsonObject): JsonObject {
        require(
            updates.keys.all {
                it in original && it != IMAGE_WIDGET_URI && it != SLIDESHOW_WIDGET_URIS || it in assetFields
            },
        )
        val params = AgentParameters(updates, emptySet())
        val merged = (original + (updates - assetFields)).toMutableMap()
        if (IMAGE_ASSET_ID in updates) {
            val id = params.nullableString(IMAGE_ASSET_ID)
            merged[IMAGE_WIDGET_URI] = JsonPrimitive(id?.let { media.resolve(it) }.orEmpty())
        }
        if (SLIDESHOW_ASSET_IDS in updates) {
            val ids = params.stringList(SLIDESHOW_ASSET_IDS)
            require(ids.size <= 32)
            merged[SLIDESHOW_WIDGET_URIS] = JsonPrimitive(ids.map { media.resolve(it) }.joinToString("\n"))
        }
        if (BROWSER_URL in updates) {
            val uri = URI.create(params.string(BROWSER_URL))
            require(uri.scheme in setOf("https", "http") && uri.host != null && uri.userInfo == null)
        }
        return JsonObject(merged)
    }

    private fun validateWidgetConfig(config: WidgetConfiguration) {
        require(config.chatOverlayWidthDp in 100..400 && config.chatOverlayHeightDp in 100..600)
        require(config.chatOverlayBackgroundAlpha in 0f..1f && config.chatOverlayFontSizeSp in 8..20)
        require(config.batteryLowThresholdPercent in 5..50 && config.gridOverlaySpacingDp in 10..100)
        require(config.imageWidgetSizeDp in 20..400 && config.imageWidgetOpacity in 0f..1f)
        require(config.qrCodeWidgetSizeDp in 120..600 && config.qrCodeWidgetOpacity in 0f..1f)
        require(config.slideshowWidgetSizeDp in 120..600 && config.slideshowWidgetIntervalSeconds in 5..3600)
        require(config.pomodoroWorkDurationMinutes in 1..120 && config.pomodoroBreakDurationMinutes in 1..60)
        require(config.browserWidth in 1..4096 && config.browserHeight in 1..4096)
    }

    private fun publicScene(scene: StreamScene): JsonObject = buildJsonObject {
        val encoded = encodeScene(scene)
        for (field in sceneFields - COMPOSITION) put(field, encoded.getValue(field))
        put("id", scene.id)
        put(
            COMPOSITION,
            scene.composition?.let { graph ->
                val sanitized = graph.copy(
                    sources = graph.sources.map { source ->
                        when (source.type) {
                            SceneSourceType.IMAGE, SceneSourceType.VIDEO -> source.copy(
                                locator = media.publicId(source.locator)?.let { ASSET_PREFIX + it } ?: "local",
                            )
                            else -> source
                        }
                    },
                )
                json.encodeToJsonElement(SceneComposition.serializer(), sanitized)
            } ?: JsonNull,
        )
    }

    private fun publicWidget(widget: StreamWidget): JsonObject = buildJsonObject {
        val encoded = encodeWidget(widget)
        for (field in widgetFields - CONFIGURATION) put(field, encoded.getValue(field))
        put("id", widget.id)
        put(
            CONFIGURATION,
            buildJsonObject {
                val original = encoded[CONFIGURATION] as JsonObject
                for ((key, value) in original - privateWidgetFields) put(key, value)
                put(BROWSER_URL, agentEndpointOrigin(widget.configuration.browserUrl))
                put(IMAGE_ASSET_ID, media.publicId(widget.configuration.imageWidgetUri)?.let(::JsonPrimitive) ?: JsonNull)
                put(
                    SLIDESHOW_ASSET_IDS,
                    JsonArray(
                        widget.configuration.slideshowWidgetUris.split('\n', ';').asSequence()
                            .mapNotNull(media::publicId).map(::JsonPrimitive).toList(),
                    ),
                )
            },
        )
    }

    private fun encodeScene(scene: StreamScene) = json.encodeToJsonElement(StreamScene.serializer(), scene) as JsonObject
    private fun encodeWidget(widget: StreamWidget) = json.encodeToJsonElement(StreamWidget.serializer(), widget) as JsonObject

    private companion object {
        const val BROWSER_URL = "browserUrl"
        const val COMPOSITION = "composition"
        const val CONFIGURATION = "configuration"
        const val ENABLED = "enabled"
        const val EXPECTED_REVISION = "expectedRevision"
        const val IMAGE_ASSET_ID = "imageAssetId"
        const val IMAGE_WIDGET_URI = "imageWidgetUri"
        const val SLIDESHOW_ASSET_IDS = "slideshowAssetIds"
        const val SLIDESHOW_WIDGET_URIS = "slideshowWidgetUris"
        const val WIDGETS = "widgets"
        const val ASSET_PREFIX = "asset:"
        val json = Json { encodeDefaults = true }
        val sceneFields = setOf("name", ENABLED, "cameraId", WIDGETS, "videoSource", COMPOSITION)
        val widgetFields = setOf("name", ENABLED, "type", CONFIGURATION)
        val assetFields = setOf(IMAGE_ASSET_ID, SLIDESHOW_ASSET_IDS)
        val privateWidgetFields = setOf(IMAGE_WIDGET_URI, SLIDESHOW_WIDGET_URIS, BROWSER_URL)
    }
}
