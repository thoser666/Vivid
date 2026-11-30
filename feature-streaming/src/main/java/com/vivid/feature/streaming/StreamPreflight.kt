package com.vivid.feature.streaming

import androidx.annotation.StringRes

/**
 * Eine Zeile im Vor-Go-Live-Panel: ein Befund des Selbst-Checks oder die
 * Encoder-Modus-Zeile. Die UI loest [messageRes] mit [formatArgs] auf und
 * stellt [prefixRes] voran (Befunde des zweiten Ziels).
 */
internal data class PreflightFinding(
    val isError: Boolean,
    @StringRes val messageRes: Int,
    val formatArgs: List<String> = emptyList(),
    @StringRes val prefixRes: Int = 0,
)

/**
 * Bildet den Stand von Selbst-Check und Encoder-Diagnose auf die Panel-Zeilen ab
 * (#484) — reine Funktion, damit die Reihenfolge und die Encoder-Regel ohne UI
 * testbar sind.
 *
 * - Fehler stehen vor Warnungen; innerhalb einer Gruppe bleibt die Reihenfolge
 *   des Validators erhalten ([sortedBy] ist stabil).
 * - Die Encoder-Zeile kommt hinzu, sobald der Encoder CBR anbietet und trotzdem
 *   VBR faehrt (Exynos/Tensor, #429/VIVID-5Q) oder CBR gar nicht kann. Sie ist
 *   eine Warnung: der Stream startet in beiden Faellen.
 */
internal fun preflightFindings(
    issues: List<StreamConfigIssue>,
    diagnostics: EncoderBitrateDiagnostics?,
): List<PreflightFinding> {
    val findings = issues
        .sortedBy { if (it.severity == ConfigIssueSeverity.ERROR) 0 else 1 }
        .mapTo(mutableListOf()) {
            PreflightFinding(
                isError = it.severity == ConfigIssueSeverity.ERROR,
                messageRes = it.messageRes,
                formatArgs = it.formatArgs,
                prefixRes = it.prefixRes,
            )
        }
    if (diagnostics != null && (diagnostics.cbrMismatch || !diagnostics.cbrSupported)) {
        findings += PreflightFinding(
            isError = false,
            messageRes = if (diagnostics.cbrMismatch) {
                R.string.streaming_preflight_encoder_cbr_mismatch
            } else {
                R.string.streaming_preflight_encoder_vbr_only
            },
            formatArgs = listOf(diagnostics.encoderName, diagnostics.mode.name),
        )
    }
    return findings
}
