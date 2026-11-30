package com.vivid.feature.streaming

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Deckt die Abbildung des Selbst-Checks auf die Panel-Zeilen ab (#484):
 * Fehler vor Warnungen, und die Encoder-Zeile genau dann, wenn der Encoder CBR
 * anbietet und trotzdem VBR faehrt (Exynos/Tensor, #429) oder CBR nicht kann.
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
}
