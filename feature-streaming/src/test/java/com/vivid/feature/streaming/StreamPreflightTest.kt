package com.vivid.feature.streaming

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Deckt die Abbildung des Selbst-Checks auf die Panel-Zeilen ab (#484):
 * Fehler vor Warnungen, die Encoder-Zeile genau dann, wenn der Encoder CBR
 * anbietet und trotzdem VBR faehrt (Exynos/Tensor, #429) oder CBR nicht kann,
 * und welche Zeilen das Panel von selbst oeffnen.
 */
class StreamPreflightTest {

    private fun diagnostics(mode: EncoderBitrateMode, cbr: Boolean) =
        EncoderBitrateDiagnostics("c2.exynos.h264.encoder", mode, cbr, 2_000)

    @Test
    fun `errors come first and keep their validator order`() {
        val findings = preflightFindings(
            listOf(
                StreamConfigIssue(ConfigIssueSeverity.WARNING, R.string.stream_error_no_key),
                StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_bad_scheme, listOf("http")),
                StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_no_host),
            ),
            diagnostics = null,
        )

        assertEquals(
            listOf(R.string.stream_error_bad_scheme, R.string.stream_error_no_host, R.string.stream_error_no_key),
            findings.map { it.messageRes },
        )
        assertEquals(listOf(true, true, false), findings.map { it.isError })
        assertEquals(listOf("http"), findings.first().formatArgs)
    }

    @Test
    fun `a CBR-capable encoder that runs VBR adds the mismatch row`() {
        val findings = preflightFindings(emptyList(), diagnostics(EncoderBitrateMode.VBR, cbr = true))

        assertEquals(1, findings.size)
        val row = findings.single()
        assertEquals(R.string.streaming_preflight_encoder_cbr_mismatch, row.messageRes)
        assertEquals(listOf("c2.exynos.h264.encoder", "VBR"), row.formatArgs)
        assertFalse(row.isError, "the stream still starts in VBR")
    }

    @Test
    fun `an encoder without CBR support adds the VBR-only row`() {
        val row = preflightFindings(emptyList(), diagnostics(EncoderBitrateMode.VBR, cbr = false)).single()

        assertEquals(R.string.streaming_preflight_encoder_vbr_only, row.messageRes)
        assertEquals(listOf("c2.exynos.h264.encoder", "VBR"), row.formatArgs)
        assertFalse(row.isError)
    }

    @Test
    fun `a CBR encoder adds no encoder row`() {
        assertTrue(preflightFindings(emptyList(), diagnostics(EncoderBitrateMode.CBR, cbr = true)).isEmpty())
    }

    @Test
    fun `without diagnostics the panel only shows the validator findings`() {
        val findings = preflightFindings(
            listOf(StreamConfigIssue(ConfigIssueSeverity.WARNING, R.string.stream_error_no_key)),
            diagnostics = null,
        )

        assertEquals(listOf(R.string.stream_error_no_key), findings.map { it.messageRes })
    }

    @Test
    fun `the secondary target prefix stays on its row`() {
        val row = preflightFindings(
            listOf(
                StreamConfigIssue(
                    ConfigIssueSeverity.WARNING,
                    R.string.stream_error_no_key,
                    prefixRes = R.string.stream_secondary_label,
                ),
            ),
            diagnostics = null,
        ).single()

        assertEquals(R.string.stream_secondary_label, row.prefixRes)
    }

    private fun granted() = PreflightPermissions(camera = true, microphone = true, notifications = true)

    @Test
    fun `a missing permission is a dismissible warning that opens the app settings`() {
        val rows = preflightFindings(
            emptyList(),
            diagnostics = null,
            permissions = granted().copy(microphone = false),
        )
        val row = rows.single {
            it.messageRes == R.string.streaming_preflight_permission_microphone_missing
        }

        assertEquals(3, rows.size)
        assertEquals(PreflightState.WARNING, row.state)
        assertEquals(R.string.streaming_preflight_permission_microphone_missing, row.messageRes)
        assertEquals(PreflightFix.APP_SETTINGS, row.fix)
        assertFalse(row.surfacesUnprompted, "a permission row must not open the panel on entry")
    }

    @Test
    fun `granted permissions are listed as ok rows without a fix`() {
        val rows = preflightFindings(emptyList(), diagnostics = null, permissions = granted())

        assertEquals(3, rows.size)
        assertTrue(rows.all { it.state == PreflightState.OK && it.fix == null })
    }

    @Test
    fun `every configuration finding links to the stream settings`() {
        val rows = preflightFindings(
            listOf(
                StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_no_url),
                StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_bad_scheme, listOf("http")),
                StreamConfigIssue(ConfigIssueSeverity.WARNING, R.string.stream_error_no_key),
            ),
            diagnostics = null,
        )

        assertTrue(rows.all { it.fix == PreflightFix.STREAM_SETTINGS })
    }

    @Test
    fun `a failed target is a warning with a settings shortcut`() {
        val row = preflightFindings(
            emptyList(),
            diagnostics = null,
            preconditions = PreflightPreconditions(targetReachable = false),
        ).single()

        assertEquals(PreflightState.WARNING, row.state)
        assertEquals(R.string.streaming_preflight_precondition_target_failed, row.messageRes)
        assertEquals(PreflightFix.STREAM_SETTINGS, row.fix)
    }

    @Test
    fun `a scene without a video source is a warning`() {
        val row = preflightFindings(
            emptyList(),
            diagnostics = null,
            preconditions = PreflightPreconditions(hasVideoSource = false),
        ).single()

        assertEquals(PreflightState.WARNING, row.state)
        assertEquals(R.string.streaming_preflight_precondition_no_source, row.messageRes)
    }

    @Test
    fun `low free storage is a dimissible warning before go-live`() {
        val row = preflightFindings(
            emptyList(),
            diagnostics = null,
            preconditions = PreflightPreconditions(lowStorageWarning = true),
        ).single()

        assertEquals(PreflightState.WARNING, row.state)
        assertEquals(R.string.streaming_preflight_low_storage_warning, row.messageRes)
        assertFalse(row.surfacesUnprompted)
    }

    @Test
    fun `another running stream is a blocking error`() {
        val row = preflightFindings(
            emptyList(),
            diagnostics = null,
            preconditions = PreflightPreconditions(streamAlreadyRunning = true),
        ).single()

        assertEquals(PreflightState.ERROR, row.state)
        assertTrue(row.isError)
        assertEquals(R.string.streaming_preflight_precondition_stream_running, row.messageRes)
    }

    @Test
    fun `only self-check and encoder findings open the panel on their own`() {
        val configError = preflightFindings(
            listOf(StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_bad_scheme, listOf("http"))),
            diagnostics = null,
        )
        assertTrue(preflightPrompt(configError, warningsAcknowledged = false))
        assertTrue(preflightPrompt(configError, warningsAcknowledged = true), "errors always surface")

        val encoder = preflightFindings(emptyList(), diagnostics(EncoderBitrateMode.VBR, cbr = true))
        assertTrue(preflightPrompt(encoder, warningsAcknowledged = false))
        assertFalse(preflightPrompt(encoder, warningsAcknowledged = true), "quittierte Warnungen fragen nicht erneut")

        // Berechtigungen und Preconditions warten auf den Startversuch.
        val runtimeOnly = preflightFindings(
            emptyList(),
            diagnostics = null,
            permissions = PreflightPermissions(camera = false, microphone = false, notifications = false),
            preconditions = PreflightPreconditions(hasVideoSource = false, targetReachable = false),
        )
        assertEquals(5, runtimeOnly.size)
        assertTrue(runtimeOnly.none { it.surfacesUnprompted })
        assertFalse(preflightPrompt(runtimeOnly, warningsAcknowledged = false))
    }

    @Test
    fun `a missing url waits for the start attempt while other findings surface`() {
        val rows = preflightFindings(
            listOf(
                StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_no_url),
                StreamConfigIssue(ConfigIssueSeverity.ERROR, R.string.stream_error_no_host),
            ),
            diagnostics = null,
        )

        assertEquals(listOf(false, true), rows.map { it.surfacesUnprompted })
        assertTrue(preflightPrompt(rows, warningsAcknowledged = false), "der andere Fehler oeffnet weiterhin")
    }

    @Test
    fun `permission rows follow the configuration findings`() {
        val rows = preflightFindings(
            listOf(StreamConfigIssue(ConfigIssueSeverity.WARNING, R.string.stream_error_no_key)),
            diagnostics = null,
            permissions = PreflightPermissions(camera = true, microphone = false, notifications = true),
        )

        assertEquals(R.string.stream_error_no_key, rows.first().messageRes)
        assertEquals(R.string.streaming_preflight_permission_microphone_missing, rows[1].messageRes)
        assertTrue(rows.drop(2).all { it.state == PreflightState.OK })
    }
}
