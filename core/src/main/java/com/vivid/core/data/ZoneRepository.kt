package com.vivid.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.vivid.core.remote.AgentRevision
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistiert die manuellen Anonymisierungs-Zonen (Stufe 1 der Skizze
 * docs/architecture/privacy-anonymization.md) in derselben Preferences-
 * DataStore wie [SettingsRepository]/[SceneRepository].
 *
 * Die Zonen-Liste liegt als JSON-String unter einem einzigen Key
 * (`privacy_zones_json`), der Master-Toggle „Anonymisierung“ als
 * `privacy_enabled`, der P2-Toggle „Gesichter unkenntlich machen“ als
 * `face_blur_enabled`, der P2b-Toggle „Ganzbild verpixeln“ als
 * `full_frame_blur_enabled` und der P4.1-Toggle „Umgebung verpixeln“ als
 * `environment_blur_enabled`. JSON (kotlinx.serialization) statt Einzel-Keys
 * hält das Schema erweiterbar: neue Felder in [PrivacyZone] sind
 * abwärtskompatibel (decode mit `ignoreUnknownKeys` analog zum Rest des
 * Projekts).
 *
 * Die Liste ist auf [PrivacyZone.MAX_ZONES] Einträge begrenzt (der
 * Privacy-Shader trägt 8 Ellipsen-Slots: 4 Zonen + 4 Gesichter ab P2) —
 * ältere Einträge fallen beim Überschreiten hinten heraus.
 */
@Singleton
class ZoneRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    data class Configuration(
        val enabled: Boolean,
        val faceBlur: Boolean,
        val fullFrameBlur: Boolean,
        val environmentBlur: Boolean,
        val zones: List<PrivacyZone>,
        val revision: String,
    )

    private object PrefKeys {
        val ZONES_JSON = stringPreferencesKey("privacy_zones_json")
        val PRIVACY_ENABLED = booleanPreferencesKey("privacy_enabled")
        val FACE_BLUR_ENABLED = booleanPreferencesKey("face_blur_enabled")
        val FULL_FRAME_BLUR_ENABLED = booleanPreferencesKey("full_frame_blur_enabled")
        val ENVIRONMENT_BLUR_ENABLED = booleanPreferencesKey("environment_blur_enabled")
    }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    val configuration: Flow<Configuration> = dataStore.data.map(::configuration)

    suspend fun configure(expected: String, update: (Configuration) -> Configuration): Configuration {
        val committed = dataStore.edit { prefs ->
            val current = configuration(prefs)
            AgentRevision.check(expected, current.revision)
            val next = update(current)
            require(next.zones.size <= PrivacyZone.MAX_ZONES)
            prefs[PrefKeys.PRIVACY_ENABLED] = next.enabled
            prefs[PrefKeys.FACE_BLUR_ENABLED] = next.faceBlur
            prefs[PrefKeys.FULL_FRAME_BLUR_ENABLED] = next.fullFrameBlur
            prefs[PrefKeys.ENVIRONMENT_BLUR_ENABLED] = next.environmentBlur
            prefs[PrefKeys.ZONES_JSON] = json.encodeToString(next.zones)
        }
        return configuration(committed)
    }

    private fun configuration(prefs: Preferences): Configuration {
        val enabled = prefs[PrefKeys.PRIVACY_ENABLED] ?: false
        val faceBlur = prefs[PrefKeys.FACE_BLUR_ENABLED] ?: false
        val fullFrameBlur = prefs[PrefKeys.FULL_FRAME_BLUR_ENABLED] ?: false
        val environmentBlur = prefs[PrefKeys.ENVIRONMENT_BLUR_ENABLED] ?: false
        val raw = prefs[PrefKeys.ZONES_JSON].orEmpty()
        val revision = AgentRevision.of("privacy", listOf(enabled, faceBlur, fullFrameBlur, environmentBlur, raw).toString())
        return Configuration(enabled, faceBlur, fullFrameBlur, environmentBlur, decodeZones(raw), revision)
    }

    /** Alle gespeicherten Zonen in Anlage-Reihenfolge (max. [PrivacyZone.MAX_ZONES]). */
    val zonesFlow: Flow<List<PrivacyZone>> = dataStore.data.map { prefs ->
        decodeZones(prefs[PrefKeys.ZONES_JSON] ?: "")
    }

    /** Master-Toggle „Anonymisierung“ (Default aus — der Streamer entscheidet). */
    val privacyEnabledFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[PrefKeys.PRIVACY_ENABLED] ?: false
    }

    /**
     * P2-Toggle „Gesichter unkenntlich machen“ (Default aus). Wirkt nur
     * zusätzlich zum Master-Toggle — die Engine zieht beide zusammen und
     * schaltet die Hardware-Erkennung nur dann an (Skizze §5, P2).
     */
    val faceBlurEnabledFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[PrefKeys.FACE_BLUR_ENABLED] ?: false
    }

    /**
     * P2b-Toggle „Ganzbild verpixeln“ (Default aus). Wirkt nur zusätzlich
     * zum Master-Toggle und **unabhängig** von Zonen/Gesichtern: das ganze
     * Bild wird grob verpixelt, damit Architektur und Umgebung den Standort
     * nicht verraten (Skizze §5, P2b).
     */
    val fullFrameBlurEnabledFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[PrefKeys.FULL_FRAME_BLUR_ENABLED] ?: false
    }

    /**
     * P4.1-Toggle „Umgebung verpixeln“ (Default aus). Wirkt nur zusätzlich
     * zum Master-Toggle: alles außerhalb der Personen-Maske wird grob
     * verpixelt, die Person bleibt scharf (Skizze §11.4/§11.9).
     */
    val environmentBlurEnabledFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[PrefKeys.ENVIRONMENT_BLUR_ENABLED] ?: false
    }

    /**
     * Ersetzt die komplette Zonen-Liste (der Zonen-Editor editiert immer die
     * ganze Liste; das ist einfacher und race-freier als Einzel-CRUD).
     * Mehr als [PrivacyZone.MAX_ZONES] Einträge werden auf die ersten
     * [PrivacyZone.MAX_ZONES] beschnitten.
     */
    suspend fun setZones(zones: List<PrivacyZone>) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.ZONES_JSON] = json.encodeToString(zones.take(PrivacyZone.MAX_ZONES))
        }
    }

    /** Setzt den Master-Toggle „Anonymisierung“. */
    suspend fun setPrivacyEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.PRIVACY_ENABLED] = enabled
        }
    }

    /** Setzt den P2-Toggle „Gesichter unkenntlich machen“. */
    suspend fun setFaceBlurEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.FACE_BLUR_ENABLED] = enabled
        }
    }

    /** Setzt den P2b-Toggle „Ganzbild verpixeln“. */
    suspend fun setFullFrameBlurEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.FULL_FRAME_BLUR_ENABLED] = enabled
        }
    }

    /** Setzt den P4.1-Toggle „Umgebung verpixeln“. */
    suspend fun setEnvironmentBlurEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PrefKeys.ENVIRONMENT_BLUR_ENABLED] = enabled
        }
    }

    private fun decodeZones(raw: String): List<PrivacyZone> {
        if (raw.isBlank()) return emptyList()
        // Defensiv: eine beschädigte JSON-Zelle (z. B. durch einen Abbruch beim
        // Schreiben) darf die App nicht am Start hindern — leer statt Crash.
        return runCatching {
            json.decodeFromString<List<PrivacyZone>>(raw)
        }.getOrNull().orEmpty().take(PrivacyZone.MAX_ZONES)
    }
}
