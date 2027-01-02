package com.vivid.feature.streaming

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Schweregrad einer Zeile im Vor-Go-Live-Panel (#484). */
internal enum class PreflightState {
    /** Blockiert den Start. */
    ERROR,

    /** Startet, verlangt aber einmal pro Session ein bewusstes "Trotzdem starten". */
    WARNING,

    /** Nur Status (z. B. erteilte Berechtigung). */
    OK,
}

/**
 * Screen, der einen Befund behebt. Das Panel verlinkt dorthin, statt den
 * Nutzer die Einstellung suchen zu lassen (#484).
 */
internal enum class PreflightFix(@StringRes val labelRes: Int) {
    /** Stream-Ziel (URL, Key, TLS) in den App-Einstellungen. */
    STREAM_SETTINGS(R.string.streaming_preflight_fix_settings),

    /** Systemeinstellungen der App (Berechtigungen). */
    APP_SETTINGS(R.string.streaming_preflight_fix_permissions),
}

/**
 * Eine Zeile im Vor-Go-Live-Panel: ein Befund des Selbst-Checks, die
 * Encoder-Modus-Zeile, eine Berechtigung oder eine Precondition. Die UI loest
 * [messageRes] mit [formatArgs] auf und stellt [prefixRes] voran (Befunde des
 * zweiten Ziels).
 */
internal data class PreflightFinding(
    val state: PreflightState,
    @StringRes val messageRes: Int,
    val formatArgs: List<String> = emptyList(),
    @StringRes val prefixRes: Int = 0,
    val fix: PreflightFix? = null,
    /**
     * Ob die Zeile das Panel schon ohne Startversuch oeffnet. Nur Befunde des
     * Selbst-Checks und der Encoder-Diagnose tun das; Berechtigungs- und
     * Precondition-Zeilen erscheinen erst im geoeffneten Panel, damit ein
     * frisch installierter Zustand nicht sofort ein Panel aufzwingt.
     */
    val surfacesUnprompted: Boolean = false,
) {
    val isError: Boolean get() = state == PreflightState.ERROR
    val isWarning: Boolean get() = state == PreflightState.WARNING
}

/** Aktueller Berechtigungsstand fuer die Panel-Zeilen (Kamera, Mikrofon, Benachrichtigungen). */
internal data class PreflightPermissions(
    val camera: Boolean,
    val microphone: Boolean,
    val notifications: Boolean,
)

/**
 * Preconditions vor dem Go-Live: aktive Videoquelle, erreichbares Ziel und
 * keine bereits laufende Uebertragung.
 */
internal data class PreflightPreconditions(
    val hasVideoSource: Boolean = true,
    val targetReachable: Boolean = true,
    val streamAlreadyRunning: Boolean = false,
    /** True when free storage is below the recording warning threshold (#584). */
    val lowStorageWarning: Boolean = false,
)

/**
 * Merkt sich pro App-Session (Prozess), dass der Nutzer die Warnungen einmal
 * gesehen und "Trotzdem starten" gewaehlt hat. Ein Wechsel des Screens oder
 * eine Neuzusammensetzung fragt deshalb nicht erneut (#484).
 */
internal object PreflightSession {
    var warningsAcknowledged by mutableStateOf(false)
}

/** Befunde, die das Stream-Ziel in den Einstellungen beheben. */
private val STREAM_SETTINGS_ISSUES = setOf(
    R.string.stream_error_no_url,
    R.string.stream_error_bad_scheme,
    R.string.stream_error_no_host,
    R.string.stream_error_host_is_scheme,
    R.string.stream_error_no_key,
    R.string.stream_error_srt_tls,
)

/**
 * Bildet den Stand von Selbst-Check, Encoder-Diagnose, Berechtigungen und
 * Preconditions auf die Panel-Zeilen ab (#484) — reine Funktion, damit
 * Reihenfolge und Blockier-Regel ohne UI testbar sind.
 *
 * - Fehler stehen vor Warnungen vor Status-Zeilen; innerhalb einer Gruppe
 *   bleibt die Reihenfolge des Validators erhalten ([partition] ist stabil).
 * - Die Encoder-Zeile kommt hinzu, sobald der Encoder CBR anbietet und trotzdem
 *   VBR faehrt (Exynos/Tensor, #429/VIVID-5Q) oder CBR gar nicht kann. Sie ist
 *   eine Warnung: der Stream startet in beiden Faellen.
 * - Nur [PreflightState.ERROR] blockiert den Start; Berechtigungs- und
 *   Precondition-Zeilen sind Warnungen bzw. Status.
 */
internal fun preflightFindings(
    issues: List<StreamConfigIssue>,
    diagnostics: EncoderBitrateDiagnostics?,
    permissions: PreflightPermissions? = null,
    preconditions: PreflightPreconditions = PreflightPreconditions(),
): List<PreflightFinding> {
    val fromIssues = issues
        .sortedBy { if (it.severity == ConfigIssueSeverity.ERROR) 0 else 1 }
        .map { issue ->
            PreflightFinding(
                state = if (issue.severity == ConfigIssueSeverity.ERROR) {
                    PreflightState.ERROR
                } else {
                    PreflightState.WARNING
                },
                messageRes = issue.messageRes,
                formatArgs = issue.formatArgs,
                prefixRes = issue.prefixRes,
                fix = if (issue.messageRes in STREAM_SETTINGS_ISSUES) PreflightFix.STREAM_SETTINGS else null,
                // Eine fehlende URL ist erst nach einem Startversuch ein Panel-Grund.
                surfacesUnprompted = issue.messageRes != R.string.stream_error_no_url,
            )
        }
    val encoder = diagnostics?.takeIf { it.cbrMismatch || !it.cbrSupported }?.let {
        PreflightFinding(
            state = PreflightState.WARNING,
            messageRes = if (it.cbrMismatch) {
                R.string.streaming_preflight_encoder_cbr_mismatch
            } else {
                R.string.streaming_preflight_encoder_vbr_only
            },
            formatArgs = listOf(it.encoderName, it.mode.name),
            surfacesUnprompted = true,
        )
    }
    val runtimeRows = permissions?.let(::permissionRows).orEmpty()
    val (errors, warnings) = fromIssues.partition { it.isError }
    return buildList {
        addAll(errors)
        if (preconditions.streamAlreadyRunning) {
            add(PreflightFinding(PreflightState.ERROR, R.string.streaming_preflight_precondition_stream_running))
        }
        addAll(warnings)
        if (!preconditions.hasVideoSource) {
            add(PreflightFinding(PreflightState.WARNING, R.string.streaming_preflight_precondition_no_source))
        }
        if (!preconditions.targetReachable) {
            add(
                PreflightFinding(
                    PreflightState.WARNING,
                    R.string.streaming_preflight_precondition_target_failed,
                    fix = PreflightFix.STREAM_SETTINGS,
                ),
            )
        }
        if (preconditions.lowStorageWarning) {
            add(PreflightFinding(PreflightState.WARNING, R.string.streaming_preflight_low_storage_warning))
        }
        addAll(runtimeRows.filter { it.isWarning })
        if (encoder != null) add(encoder)
        addAll(runtimeRows.filter { it.state == PreflightState.OK })
    }
}

/**
 * Ob das Panel ohne Startversuch erscheinen soll: ein Befund des Selbst-Checks
 * oder der Encoder-Diagnose, solange die Warnungen nicht quittiert sind (#484).
 */
internal fun preflightPrompt(findings: List<PreflightFinding>, warningsAcknowledged: Boolean): Boolean =
    findings.any { it.surfacesUnprompted && (it.isError || (it.isWarning && !warningsAcknowledged)) }

/** Kamera, Mikrofon und Benachrichtigungen als Status- bzw. Warnzeilen. */
private fun permissionRows(permissions: PreflightPermissions): List<PreflightFinding> = listOf(
    permissionRow(
        granted = permissions.camera,
        grantedRes = R.string.streaming_preflight_permission_camera_granted,
        missingRes = R.string.streaming_preflight_permission_camera_missing,
    ),
    permissionRow(
        granted = permissions.microphone,
        grantedRes = R.string.streaming_preflight_permission_microphone_granted,
        missingRes = R.string.streaming_preflight_permission_microphone_missing,
    ),
    permissionRow(
        granted = permissions.notifications,
        grantedRes = R.string.streaming_preflight_permission_notifications_granted,
        missingRes = R.string.streaming_preflight_permission_notifications_missing,
    ),
)

private fun permissionRow(
    granted: Boolean,
    @StringRes grantedRes: Int,
    @StringRes missingRes: Int,
) = PreflightFinding(
    state = if (granted) PreflightState.OK else PreflightState.WARNING,
    messageRes = if (granted) grantedRes else missingRes,
    fix = if (granted) null else PreflightFix.APP_SETTINGS,
    surfacesUnprompted = false,
)
