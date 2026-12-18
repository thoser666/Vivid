package com.vivid.feature.streaming

import androidx.annotation.StringRes

/**
 * Grenze zwischen RootEncoder und Vivid für Kamerafehler (#497/#500/#499/#350/#336/#412).
 *
 * RootEncoder 2.7.5 meldet Kamerafehler nur als Strings (`CameraCallbacks.onCameraError`
 * und `onCameraDisconnected`). Die App darf diese Texte nicht über ihren ganzen Code
 * verteilt auswerten: `Configuration failed` und `Create capture session failed: …`
 * sind gescheiterte Session-Aufbauten, `Open camera … failed` / `Camera no detected` /
 * `disconnected` beschreiben einen Gerätezustand, und #497 (`High-speed camera
 * disconnected`) stammt aus der app-eigenen [HighSpeedGlBridge], nicht aus RootEncoder.
 *
 * [classifyRootEncoderCameraError] ist die einzige Stelle, die die RootEncoder-Texte
 * kennt. Die Rohwerte bleiben für Log und Sentry unverändert; klassifiziert wird nur
 * für Verhalten (Fallback, Meldung) und Log-Stufe ([isExpectedCameraOperatingState]).
 */
internal enum class CameraFailureSource {
    /** Callback-Text aus RootEncoder (`Camera2ApiManager`). */
    ROOT_ENCODER,

    /** Fehler der app-eigenen Hochgeschwindigkeits-Bridge (`HighSpeedGlBridge`, #497). */
    APP_BRIDGE,
}

internal enum class CameraFailureKind {
    /** RootEncoder `onConfigureFailed` (`Configuration failed`, #350/#499/#500). */
    SESSION_CONFIGURATION_FAILED,

    /** RootEncoder `startPreview`-Catch (`Create capture session failed: …`, #336). */
    SESSION_CREATION_FAILED,

    /** RootEncoder `openCameraId`/`onError` (`Open camera … failed`, #412). */
    CAMERA_OPEN_FAILED,

    /** RootEncoder `CameraOpenException: Camera no detected`. */
    CAMERA_MISSING,

    /** RootEncoder `onCameraDisconnected` (Gerät von außen getrennt). */
    CAMERA_DISCONNECTED,

    /** RootEncoder `Camera recover exhausted …`. */
    CAMERA_RECOVERY_EXHAUSTED,

    /** App-eigene Bridge getrennt/fehlgeschlagen (#497). */
    HIGH_SPEED_CAPTURE_FAILED,

    /** Unbekannter Text: bleibt fail-safe ein Fehler-Event. */
    UNKNOWN,
}

internal data class CameraFailure(
    val kind: CameraFailureKind,
    val source: CameraFailureSource,
    val raw: String,
) {
    /** Nur diese beiden Familien sind Kandidaten für den einmaligen Geräte-Fallback. */
    val isSessionSetupFailure: Boolean
        get() = kind == CameraFailureKind.SESSION_CONFIGURATION_FAILED ||
            kind == CameraFailureKind.SESSION_CREATION_FAILED

    /** Erwarteter Gerätezustand (kein Defekt, [Timber.w]); Session-Defekte bleiben `false`. */
    val isExpectedDeviceState: Boolean
        get() = kind == CameraFailureKind.CAMERA_OPEN_FAILED ||
            kind == CameraFailureKind.CAMERA_MISSING ||
            kind == CameraFailureKind.CAMERA_DISCONNECTED ||
            kind == CameraFailureKind.CAMERA_RECOVERY_EXHAUSTED
}

/** Texte aus `Camera2ApiManager` (RootEncoder 2.7.5), bewusst an einer Stelle gebündelt. */
private const val CONFIGURE_FAILED_TEXT = "Configuration failed"
private const val CREATE_SESSION_FAILED_TEXT = "Create capture session failed"
internal const val CAMERA_DISCONNECTED_TEXT = "disconnected"
private const val CAMERA_MISSING_TEXT = "Camera no detected"
private const val RECOVERY_EXHAUSTED_TEXT = "Camera recover exhausted"

/**
 * Ordnet einen RootEncoder-Callback-Text einer stabilen Familie zu.
 *
 * Die Reihenfolge ist bindend: `Configuration failed` und `Create capture session
 * failed` sind Session-Defekte; `Open camera … failed` und `Camera no detected` sind
 * erwartete Gerätezustände. Unbekanntes bleibt [CameraFailureKind.UNKNOWN] (fail-safe).
 */
internal fun classifyRootEncoderCameraError(error: String): CameraFailure {
    val kind = when {
        error.startsWith(CONFIGURE_FAILED_TEXT) -> CameraFailureKind.SESSION_CONFIGURATION_FAILED
        error.startsWith(CREATE_SESSION_FAILED_TEXT) -> CameraFailureKind.SESSION_CREATION_FAILED
        error == CAMERA_DISCONNECTED_TEXT -> CameraFailureKind.CAMERA_DISCONNECTED
        error.contains(CAMERA_MISSING_TEXT) -> CameraFailureKind.CAMERA_MISSING
        error.startsWith(RECOVERY_EXHAUSTED_TEXT) -> CameraFailureKind.CAMERA_RECOVERY_EXHAUSTED
        error.startsWith("Open camera ") && error.contains(" failed") -> CameraFailureKind.CAMERA_OPEN_FAILED
        else -> CameraFailureKind.UNKNOWN
    }
    return CameraFailure(kind = kind, source = CameraFailureSource.ROOT_ENCODER, raw = error)
}

/** #497 entsteht in [HighSpeedGlBridge] (App-Code), nicht in RootEncoder. */
internal fun classifyExperimentalCaptureFailure(error: Throwable): CameraFailure = CameraFailure(
    kind = CameraFailureKind.HIGH_SPEED_CAPTURE_FAILED,
    source = CameraFailureSource.APP_BRIDGE,
    raw = error.message ?: error::class.java.simpleName,
)

/**
 * Lokalisierte Meldung für einen Kamerafehler, der den Stream beendet.
 *
 * Defekte Session-Aufbauten bekommen eine Konfigurationsmeldung, belegte/fehlende
 * Kameras eine Gerätezustands-Meldung. Unbekanntes fällt auf eine neutrale Kamerameldung
 * zurück, nie auf die irreführende Encoder-Vorbereitung.
 */
@StringRes
internal fun CameraFailure.messageRes(): Int = when (kind) {
    CameraFailureKind.SESSION_CONFIGURATION_FAILED,
    CameraFailureKind.SESSION_CREATION_FAILED,
    -> R.string.streaming_error_camera_configuration
    CameraFailureKind.CAMERA_OPEN_FAILED,
    CameraFailureKind.CAMERA_MISSING,
    CameraFailureKind.CAMERA_RECOVERY_EXHAUSTED,
    -> R.string.streaming_error_camera_busy
    CameraFailureKind.CAMERA_DISCONNECTED -> R.string.streaming_error_camera_disconnected
    CameraFailureKind.HIGH_SPEED_CAPTURE_FAILED,
    CameraFailureKind.UNKNOWN,
    -> R.string.streaming_error_camera_failed
}
