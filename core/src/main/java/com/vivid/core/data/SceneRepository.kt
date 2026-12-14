package com.vivid.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.vivid.core.remote.AgentRevision
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SceneRepository @Inject constructor(private val dataStore: DataStore<Preferences>) {
    val scenesFlow: Flow<List<StreamScene>> = dataStore.data.map { decodeScenes(it) }
    val widgetsFlow: Flow<List<StreamWidget>> = dataStore.data.map { decodeWidgets(it) }
    val savedLayoutFlow: Flow<SceneWidget?> = dataStore.data.map { prefs ->
        prefs[SAVED_LAYOUT]?.let { runCatching { json.decodeFromString<SceneWidget>(it) }.getOrNull() }
    }
    suspend fun saveLayout(layout: SceneWidget) { dataStore.edit { it[SAVED_LAYOUT] = json.encodeToString(layout.normalized()) } }
    val activeSceneIdFlow: Flow<String?> = dataStore.data.map { it[ACTIVE_SCENE_ID]?.takeIf(String::isNotBlank) }
    val libraryInitializedFlow: Flow<Boolean> = dataStore.data.map { it[WIDGETS_JSON] != null }

    /** Original JSON before the first layered-scene write, available for recovery/export. */
    val legacyScenesBackupFlow: Flow<String?> = dataStore.data.map { it[LEGACY_SCENES_BACKUP] }

    data class LibrarySnapshot(
        val scenes: List<StreamScene>,
        val widgets: List<StreamWidget>,
        val activeId: String?,
        val revision: String,
    )

    val librarySnapshots: Flow<LibrarySnapshot> = dataStore.data.map(::librarySnapshot).distinctUntilChanged()

    private fun librarySnapshot(prefs: Preferences) =
        LibrarySnapshot(decodeScenes(prefs), decodeWidgets(prefs), prefs[ACTIVE_SCENE_ID], libraryRevision(prefs))

    private fun libraryRevision(prefs: Preferences) = AgentRevision.of(
        "scenes",
        listOf(prefs[ACTIVE_SCENE_ID], prefs[SCENES_JSON], prefs[WIDGETS_JSON])
            .joinToString("") { value -> (value?.length ?: -1).toString() + ":" + value.orEmpty() },
    )

    private fun checkRevision(expected: String, prefs: Preferences) =
        AgentRevision.check(expected, libraryRevision(prefs))

    suspend fun saveScene(scene: StreamScene) { saveScene(scene, expectedRevision = null) }

    suspend fun saveScene(scene: StreamScene, expectedRevision: String?) = dataStore.edit { prefs ->
        expectedRevision?.let { checkRevision(it, prefs) }
        val scenes = decodeScenesForWrite(prefs)
        if (scene.composition != null && prefs[LEGACY_SCENES_BACKUP] == null) {
            prefs[LEGACY_SCENES_BACKUP] = prefs[SCENES_JSON].orEmpty()
        }
        prefs[SCENES_JSON] = json.encodeToString(
            if (scenes.any { it.id == scene.id }) {
                scenes.map { if (it.id == scene.id) scene else it }
            } else {
                scenes + scene
            },
        )
    }.let(::librarySnapshot)

    suspend fun deleteScene(id: String) { deleteScene(id, expectedRevision = null) }

    suspend fun deleteScene(id: String, expectedRevision: String?) = dataStore.edit { prefs ->
        expectedRevision?.let { checkRevision(it, prefs) }
        prefs[SCENES_JSON] = json.encodeToString(decodeScenesForWrite(prefs).filterNot { it.id == id })
        if (prefs[ACTIVE_SCENE_ID] == id) prefs.remove(ACTIVE_SCENE_ID)
    }.let(::librarySnapshot)

    suspend fun setActiveScene(id: String?) = dataStore.edit { prefs ->
        if (id == null) prefs.remove(ACTIVE_SCENE_ID) else prefs[ACTIVE_SCENE_ID] = id
    }.let { }

    suspend fun reorderScenes(ids: List<String>) { reorderScenes(ids, expectedRevision = null) }

    suspend fun reorderScenes(ids: List<String>, expectedRevision: String?) = dataStore.edit { prefs ->
        expectedRevision?.let { checkRevision(it, prefs) }
        prefs[SCENES_JSON] = json.encodeToString(order(decodeScenesForWrite(prefs), ids) { it.id })
    }.let(::librarySnapshot)

    suspend fun saveWidget(widget: StreamWidget) = saveWidgetWithSceneVisibility(widget, emptyMap())

    suspend fun saveWidgetWithSceneVisibility(widget: StreamWidget, visibility: Map<String, Boolean>) {
        saveWidgetWithSceneVisibility(widget, visibility, expectedRevision = null)
    }

    /** Global enable changes update every existing placement; content-only edits keep scene visibility. */
    suspend fun saveWidgetWithSceneVisibility(
        widget: StreamWidget,
        visibility: Map<String, Boolean>,
        expectedRevision: String?,
    ): LibrarySnapshot = dataStore.edit { prefs ->
        expectedRevision?.let { checkRevision(it, prefs) }
        val widgets = decodeWidgets(prefs)
        val previous = widgets.find { it.id == widget.id }
        val globalVisibility = previous?.takeIf { it.enabled != widget.enabled }?.let { widget.enabled }
        prefs[WIDGETS_JSON] = json.encodeToString(
            if (widgets.any { it.id == widget.id }) {
                widgets.map { if (it.id == widget.id) widget else it }
            } else {
                widgets + widget
            },
        )
        if (globalVisibility != null || visibility.isNotEmpty()) {
            prefs[SCENES_JSON] = json.encodeToString(
                decodeScenesForWrite(prefs).map { scene ->
                    updateWidgetVisibility(scene, widget.id, globalVisibility, visibility[scene.id])
                },
            )
        }
    }.let(::librarySnapshot)

    private fun updateWidgetVisibility(
        scene: StreamScene,
        widgetId: String,
        global: Boolean?,
        selected: Boolean?,
    ): StreamScene {
        val enabled = global ?: selected ?: return scene
        val placements = scene.widgets.orEmpty()
        return when {
            placements.any { it.widgetId == widgetId } -> scene.copy(
                widgets = placements.map {
                    if (it.widgetId == widgetId) it.copy(enabled = enabled) else it
                },
            )
            // Global toggles affect existing placements; only explicit selection adds one.
            selected == true -> scene.copy(widgets = placements + SceneWidget(widgetId, enabled = enabled))
            else -> scene
        }
    }

    suspend fun reorderWidgets(ids: List<String>) { reorderWidgets(ids, expectedRevision = null) }

    suspend fun reorderWidgets(ids: List<String>, expectedRevision: String?) = dataStore.edit { prefs ->
        expectedRevision?.let { checkRevision(it, prefs) }
        prefs[WIDGETS_JSON] = json.encodeToString(order(decodeWidgets(prefs), ids) { it.id })
    }.let(::librarySnapshot)

    suspend fun deleteWidget(id: String) { deleteWidget(id, expectedRevision = null) }

    suspend fun deleteWidget(id: String, expectedRevision: String?) = dataStore.edit { prefs ->
        expectedRevision?.let { checkRevision(it, prefs) }
        prefs[WIDGETS_JSON] = json.encodeToString(decodeWidgets(prefs).filterNot { it.id == id })
        prefs[SCENES_JSON] = json.encodeToString(
            decodeScenesForWrite(prefs).map { scene ->
                scene.copy(widgets = scene.widgets?.filterNot { it.widgetId == id })
            },
        )
    }.let(::librarySnapshot)

    /** One transaction; old scene-specific text settings remain separate definitions. */
    suspend fun initializeLibrary(settings: AppSettings, defaultName: String, names: Map<WidgetType, String>) {
        dataStore.edit { prefs ->
            if (prefs[WIDGETS_JSON] != null) {
                migrateLegacyPomodoro(prefs, settings, names.getValue(WidgetType.POMODORO))
                return@edit
            }
            val config = WidgetConfiguration.from(settings)
            val types = WidgetType.entries.filterNot { it == WidgetType.BROWSER }
            val widgets = types.map { type ->
                StreamWidget("legacy-${type.name}", names.getValue(type), type, configuration = config)
            }.toMutableList()
            val visible = mapOf(
                WidgetType.TEXT to settings.widgetEnabled, WidgetType.CHAT to settings.chatOverlayEnabled,
                WidgetType.IMAGE to settings.imageWidgetEnabled, WidgetType.QR_CODE to settings.qrCodeWidgetEnabled,
                WidgetType.SLIDESHOW to settings.slideshowWidgetEnabled, WidgetType.GRID to settings.gridOverlayEnabled,
                WidgetType.BATTERY to settings.batteryEnabled, WidgetType.SUBTITLES to settings.subtitlesEnabled,
                WidgetType.POMODORO to settings.pomodoroEnabled,
            )
            widgets.replaceAll { it.copy(enabled = visible[it.type] == true) }
            fun placements() = widgets.take(types.size).filter { visible[it.type] == true }.mapIndexed { index, widget ->
                SceneWidget(widget.id, x = if (index % 2 == 0) 0f else 70f, y = (index / 2 * 20f).coerceAtMost(80f))
            }
            val old = decodeScenesForWrite(prefs)
            val scenes = if (old.isEmpty()) {
                listOf(StreamScene("default", defaultName, widgets = placements()))
            } else {
                old.map { scene ->
                    migrateSceneWidgets(scene, widgets, names.getValue(WidgetType.TEXT), config, placements())
                }
            }
            prefs[WIDGETS_JSON] = json.encodeToString(widgets)
            prefs[SCENES_JSON] = json.encodeToString(scenes)
            if (prefs[ACTIVE_SCENE_ID] == null) prefs[ACTIVE_SCENE_ID] = scenes.first().id
            prefs[POMODORO_MIGRATED] = true
        }
    }

    private fun migrateSceneWidgets(
        scene: StreamScene,
        widgets: MutableList<StreamWidget>,
        textName: String,
        config: WidgetConfiguration,
        placements: List<SceneWidget>,
    ): StreamScene {
        // Explicit placements belong to managed scenes, including deliberately empty new scenes.
        if (scene.widgets != null) return scene
        val text = legacySceneText(scene, textName, config)
        widgets.add(text)
        return scene.copy(
            widgets = placements.filterNot { it.widgetId == "legacy-TEXT" } +
                if (scene.widgetEnabled) listOf(SceneWidget(text.id, x = 70f, y = 70f)) else emptyList(),
        )
    }

    private fun legacySceneText(scene: StreamScene, name: String, config: WidgetConfiguration): StreamWidget {
        return StreamWidget(
            "legacy-text-${scene.id}",
            "$name · ${scene.name}",
            WidgetType.TEXT,
            enabled = scene.widgetEnabled,
            configuration = config.copy(
                widgetShowTime = scene.widgetShowTime,
                widgetShowLocation = scene.widgetShowLocation,
                widgetShowSpeed = scene.widgetShowSpeed,
                widgetShowAltitude = scene.widgetShowAltitude,
                widgetTemplate = scene.widgetTemplate,
            ),
        )
    }

    private fun migrateLegacyPomodoro(prefs: MutablePreferences, settings: AppSettings, name: String) {
        if (prefs[POMODORO_MIGRATED] == true) return
        val widgets = decodeWidgets(prefs)
        val configured = settings.pomodoroEnabled || settings.pomodoroWorkDurationMinutes != 25 || settings.pomodoroBreakDurationMinutes != 5
        if (configured && widgets.none { it.type == WidgetType.POMODORO }) {
            val widget = StreamWidget(
                "legacy-POMODORO",
                name,
                WidgetType.POMODORO,
                enabled = settings.pomodoroEnabled,
                configuration = WidgetConfiguration.from(settings),
            )
            prefs[WIDGETS_JSON] = json.encodeToString(widgets + widget)
            if (widget.enabled) {
                val scenes = decodeScenesForWrite(prefs)
                val target = scenes.find { it.id == prefs[ACTIVE_SCENE_ID] } ?: scenes.firstOrNull()
                prefs[SCENES_JSON] = json.encodeToString(
                    scenes.map { scene ->
                        if (scene.id == target?.id && scene.widgets.orEmpty().none { it.widgetId == widget.id }) {
                            scene.copy(widgets = scene.widgets.orEmpty() + SceneWidget(widget.id))
                        } else {
                            scene
                        }
                    },
                )
            }
        }
        prefs[POMODORO_MIGRATED] = true
    }

    companion object {
        private val POMODORO_MIGRATED = booleanPreferencesKey("pomodoro_widget_migrated")
        private val LEGACY_SCENES_BACKUP = stringPreferencesKey("scenes_before_composition_json")
        private val SAVED_LAYOUT = stringPreferencesKey("scene_widget_saved_layout")
        internal val SCENES_JSON = stringPreferencesKey("scenes_json")
        internal val WIDGETS_JSON = stringPreferencesKey("scene_widgets_json")
        internal val ACTIVE_SCENE_ID = stringPreferencesKey("active_scene_id")
        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        /** Mutations must reject corrupt or future scene documents before committing a transaction. */
        private fun decodeScenesForWrite(prefs: Preferences): List<StreamScene> =
            prefs[SCENES_JSON]?.takeIf { it.isNotBlank() }?.let { json.decodeFromString<List<StreamScene>>(it) }.orEmpty()
        internal fun decodeScenes(prefs: Preferences): List<StreamScene> = decode(prefs[SCENES_JSON])
        internal fun decodeWidgets(prefs: Preferences): List<StreamWidget> = decode(prefs[WIDGETS_JSON])
        private inline fun <reified T> decode(raw: String?): List<T> =
            raw?.let { runCatching { json.decodeFromString<List<T>>(it) }.getOrNull() }.orEmpty()
        private fun <T> order(items: List<T>, ids: List<String>, id: (T) -> String): List<T> =
            ids.distinct().mapNotNull { key -> items.find { id(it) == key } } + items.filterNot { id(it) in ids }
    }
}
