package com.vivid.irlbroadcaster.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.vivid.core.ui.theme.DarkExtendedColors
import com.vivid.core.ui.theme.ExtendedColors
import com.vivid.core.ui.theme.LightExtendedColors
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Accessibility-Compliance-Tests für Vivid — echte WCAG-2.1-Messungen an den
 * Farbschemata, die die App tatsächlich ausliefert.
 *
 * Bewusst **nicht** hier geprüft: Semantics (contentDescription, Rollen,
 * stateDescription), Fokus-Reihenfolge, Sichtbarkeit des Fokusindikators,
 * 200-%-Zoom und Abschaltbarkeit von Animationen. Diese Regeln hängen am
 * gerenderten Compose-Semantics-Tree und brauchen einen echten Knoten: wo es
 * einen gibt, messen Robolectric-Tests sie direkt (der 48-dp-Touch-Target des
 * Zurück-Buttons in `AboutScreenRobolectricTest`, die Theme-Verdrahtung in
 * `VividThemeWiringTest`), alles Übrige gehört in instrumentierte Tests
 * (`app/src/androidTest`). Ein Selbstvergleich von Konstanten
 * (`assertTrue(48 >= 48)`) behauptet nur die Regel, statt sie zu prüfen — diese
 * Platzhalter wurden bewusst entfernt.
 *
 * Referenzen:
 * - WCAG 2.1: https://www.w3.org/WAI/WCAG21/Understanding/
 * - Compose Accessibility: https://developer.android.com/jetpack/compose/accessibility
 * - Material Design 3: https://m3.material.io/foundations/accessible-design
 */
class AccessibilityComplianceTest {

    private companion object {
        /** WCAG 1.4.3 — normaler Text. */
        const val TEXT_AA = 4.5

        /** WCAG 1.4.11 — Nicht-Text (Fokusindikator, Icons, Outline von Komponenten). */
        const val NON_TEXT_AA = 3.0
    }

    // --- WCAG Contrast Ratio Calculation ---

    /** Relative Luminance nach WCAG 2.1. */
    private fun Color.relativeLuminance(): Double {
        val r = if (red <= 0.03928) red / 12.92 else ((red + 0.055) / 1.055).pow(2.4)
        val g = if (green <= 0.03928) green / 12.92 else ((green + 0.055) / 1.055).pow(2.4)
        val b = if (blue <= 0.03928) blue / 12.92 else ((blue + 0.055) / 1.055).pow(2.4)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** Kontrast-Verhältnis zweier Farben nach WCAG 2.1. */
    private fun contrastRatio(color1: Color, color2: Color): Double {
        val l1 = color1.relativeLuminance()
        val l2 = color2.relativeLuminance()
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun assertContrast(
        foreground: Color,
        background: Color,
        requiredRatio: Double,
        label: String,
    ) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "❌ $label: Kontrast ${ratio.roundToDecimals(2)}:1 ist unter WCAG AA " +
                "(${requiredRatio}:1) (Vordergrund: #${foreground.toHexString()}, " +
                "Hintergrund: #${background.toHexString()})",
            ratio >= requiredRatio,
        )
    }

    private fun Double.roundToDecimals(decimals: Int): Double {
        val factor = 10.0.pow(decimals)
        return (this * factor).roundToInt() / factor
    }

    private fun Color.toHexString(): String {
        val r = (red * 255).roundToInt()
        val g = (green * 255).roundToInt()
        val b = (blue * 255).roundToInt()
        return String.format("%02X%02X%02X", r, g, b)
    }

    /** Alle drei ausgelieferten Design-Modi mit ihren erweiterten Statusfarben. */
    private fun schemes(): List<Triple<String, ColorScheme, ExtendedColors>> = listOf(
        Triple("Light", VividLightColorScheme, LightExtendedColors),
        Triple("Dark", VividDarkColorScheme, DarkExtendedColors),
        Triple("AMOLED", VividAmoledColorScheme, DarkExtendedColors),
    )

    /** Die fünf M3-Flächen-Rollen in der Reihenfolge Lowest → Highest. */
    private fun surfaceContainerRamp(scheme: ColorScheme): List<Pair<String, Color>> = listOf(
        "surfaceContainerLowest" to scheme.surfaceContainerLowest,
        "surfaceContainerLow" to scheme.surfaceContainerLow,
        "surfaceContainer" to scheme.surfaceContainer,
        "surfaceContainerHigh" to scheme.surfaceContainerHigh,
        "surfaceContainerHighest" to scheme.surfaceContainerHighest,
    )

    // --- WCAG 1.4.11: Nicht-Text-Kontrast ---

    @Test
    fun `Fokusindikator und Komponenten-Outline erfuellen WCAG 1_4_11`() {
        // `outline` zeichnet Fokusrahmen, Feldgrenzen und Icon-Outlines: 3:1 gegen
        // die Fläche, auf der sie liegen (AMOLED liegt mit 3.08:1 knapp darüber).
        schemes().forEach { (name, scheme, _) ->
            assertContrast(
                scheme.outline,
                scheme.surface,
                NON_TEXT_AA,
                "$name: outline auf surface",
            )
        }
    }

    // --- WCAG 1.4.3: Text auf semantischen Flächen ---

    @Test
    fun `Fehlerfarbe auf der Flaeche erfuellt WCAG AA`() {
        // Fehlermeldungen und Fehler-Icons stehen bei Vivid direkt auf der Fläche
        // (kein errorContainer), z. B. im OBS-/Stream-Status.
        schemes().forEach { (name, scheme, _) ->
            assertContrast(scheme.error, scheme.surface, TEXT_AA, "$name: error auf surface")
        }
    }

    @Test
    fun `Text auf jeder surfaceContainer-Rolle erfuellt WCAG AA`() {
        // Karten, Bottom-Sheets und Dialoge liegen auf surfaceContainer* — die
        // Rollen dürfen also keinen Text unlesbar machen.
        schemes().forEach { (name, scheme, _) ->
            surfaceContainerRamp(scheme).forEach { (role, surface) ->
                assertContrast(scheme.onSurface, surface, TEXT_AA, "$name/$role: onSurface")
                assertContrast(
                    scheme.onSurfaceVariant,
                    surface,
                    TEXT_AA,
                    "$name/$role: onSurfaceVariant",
                )
            }
        }
    }

    @Test
    fun `Text auf Secondary und Tertiary Containern erfuellt WCAG AA`() {
        // Badges („LIVE“, Status-Chips) nutzen Secondary/Tertiary-Container.
        schemes().forEach { (name, scheme, _) ->
            assertContrast(
                scheme.onSecondaryContainer,
                scheme.secondaryContainer,
                TEXT_AA,
                "$name: onSecondaryContainer",
            )
            assertContrast(
                scheme.onTertiaryContainer,
                scheme.tertiaryContainer,
                TEXT_AA,
                "$name: onTertiaryContainer",
            )
        }
    }

    @Test
    fun `Erweiterte Statusfarben erfuellen WCAG AA`() {
        // Warning/Success stehen direkt auf der Fläche (Stream-Zustand,
        // Verbindungshinweise) und in ihren Containern (Hinweisboxen).
        schemes().forEach { (name, scheme, extended) ->
            assertContrast(extended.warning, scheme.surface, TEXT_AA, "$name: warning auf surface")
            assertContrast(extended.success, scheme.surface, TEXT_AA, "$name: success auf surface")
            assertContrast(
                extended.onWarningContainer,
                extended.warningContainer,
                TEXT_AA,
                "$name: onWarningContainer",
            )
            assertContrast(
                extended.onSuccessContainer,
                extended.successContainer,
                TEXT_AA,
                "$name: onSuccessContainer",
            )
        }
    }
}
