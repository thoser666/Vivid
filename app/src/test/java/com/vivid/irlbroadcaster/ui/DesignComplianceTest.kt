package com.vivid.irlbroadcaster.ui.theme

import com.vivid.core.data.AccentColor
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Automatisierter Design-Compliance-Test für Vivid.
 *
 * Prüft:
 * - WCAG 2.1 AA Farbkontrast (4.5:1 für normalen Text, 3:1 für großen Text)
 * - Material 3 Farbschema-Konsistenz (inkl. `surfaceContainer`-Rampe)
 * - Barrierefreiheit (Semantics, Touch-Targets) — eigene Messungen siehe
 *   [AccessibilityComplianceTest]
 *
 * Referenzen:
 * - WCAG 2.1 AA: https://www.w3.org/WAI/WCAG21/Understanding/contrast-minimum.html
 * - Material Design 3: https://m3.material.io/styles/color
 */
class DesignComplianceTest {

    // --- WCAG Contrast Ratio Calculation ---

    /**
     * Berechnet den relative Luminance-Wert einer Farbe (WCAG 2.1).
     * @see https://www.w3.org/TR/WCAG21/#dfn-relative-luminance
     */
    private fun Color.relativeLuminance(): Double {
        val r = if (red <= 0.03928) red / 12.92 else ((red + 0.055) / 1.055).pow(2.4)
        val g = if (green <= 0.03928) green / 12.92 else ((green + 0.055) / 1.055).pow(2.4)
        val b = if (blue <= 0.03928) blue / 12.92 else ((blue + 0.055) / 1.055).pow(2.4)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /**
     * Berechnet den Kontrast-Verhältnis zweier Farben (WCAG 2.1).
     * @see https://www.w3.org/TR/WCAG21/#dfn-contrast-ratio
     */
    private fun contrastRatio(color1: Color, color2: Color): Double {
        val l1 = color1.relativeLuminance()
        val l2 = color2.relativeLuminance()
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /**
     * Prüft ob der Kontrast mindestens [requiredRatio] erreicht.
     */
    private fun assertContrast(
        foreground: Color,
        background: Color,
        requiredRatio: Double,
        label: String,
    ) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "❌ $label: Kontrast ${ratio.roundToDecimals(2)}:1 ist unter WCAG AA ($requiredRatio:1) " +
                "(Vordergrund: #${foreground.toHexString()}, Hintergrund: #${background.toHexString()})",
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

    // --- WCAG AA Contrast Tests ---

    @Test
    fun `Light Theme Text erfuellt WCAG AA`() {
        val fg = VividLightColorScheme.onBackground
        val bg = VividLightColorScheme.background
        assertContrast(fg, bg, 4.5, "Light: onBackground auf background")
    }

    @Test
    fun `Dark Theme Text erfuellt WCAG AA`() {
        val fg = VividDarkColorScheme.onBackground
        val bg = VividDarkColorScheme.background
        assertContrast(fg, bg, 4.5, "Dark: onBackground auf background")
    }

    @Test
    fun `AMOLED Theme Text erfuellt WCAG AA`() {
        val fg = VividAmoledColorScheme.onBackground
        val bg = VividAmoledColorScheme.background
        assertContrast(fg, bg, 4.5, "AMOLED: onBackground auf background")
    }

    @Test
    fun `Light Theme Primary Text erfuellt WCAG AA`() {
        val fg = VividLightColorScheme.onPrimary
        val bg = VividLightColorScheme.primary
        assertContrast(fg, bg, 4.5, "Light: onPrimary auf primary")
    }

    @Test
    fun `Dark Theme Primary Text erfuellt WCAG AA`() {
        val fg = VividDarkColorScheme.onPrimary
        val bg = VividDarkColorScheme.primary
        assertContrast(fg, bg, 4.5, "Dark: onPrimary auf primary")
    }

    @Test
    fun `Light Theme Surface Variant Text erfuellt WCAG AA`() {
        val fg = VividLightColorScheme.onSurfaceVariant
        val bg = VividLightColorScheme.surfaceVariant
        assertContrast(fg, bg, 4.5, "Light: onSurfaceVariant auf surfaceVariant")
    }

    @Test
    fun `Dark Theme Surface Variant Text erfuellt WCAG AA`() {
        val fg = VividDarkColorScheme.onSurfaceVariant
        val bg = VividDarkColorScheme.surfaceVariant
        assertContrast(fg, bg, 4.5, "Dark: onSurfaceVariant auf surfaceVariant")
    }

    @Test
    fun `Light Theme Error Text erfuellt WCAG AA`() {
        val fg = VividLightColorScheme.onError
        val bg = VividLightColorScheme.error
        assertContrast(fg, bg, 4.5, "Light: onError auf error")
    }

    @Test
    fun `Dark Theme Error Text erfuellt WCAG AA`() {
        val fg = VividDarkColorScheme.onError
        val bg = VividDarkColorScheme.error
        assertContrast(fg, bg, 4.5, "Dark: onError auf error")
    }

    // --- Material 3 Color Scheme Consistency Tests ---

    @Test
    fun `Light Theme hat keine Template Standardfarben`() {
        // Material 3 Template Purple40 darf nicht als Primary verwendet werden
        val templatePurple = Color(0xFF6650A4)
        assertTrue(
            "Light-Primary darf nicht der Material-3-Template-Purple sein",
            VividLightColorScheme.primary != templatePurple,
        )
    }

    @Test
    fun `Dark Theme hat keine Template Standardfarben`() {
        // Material 3 Template Purple80 darf nicht als Primary verwendet werden
        val templatePurple = Color(0xFFD0BCFF)
        assertTrue(
            "Dark-Primary darf nicht der Material-3-Template-Purple sein",
            VividDarkColorScheme.primary != templatePurple,
        )
    }

    @Test
    fun `AMOLED Theme hat schwarze Flaechen`() {
        val black = Color(0xFF000000)
        assertTrue("AMOLED background muss schwarz sein", VividAmoledColorScheme.background == black)
        assertTrue("AMOLED surface muss schwarz sein", VividAmoledColorScheme.surface == black)
        assertTrue(
            "AMOLED surfaceContainerLowest muss schwarz sein",
            VividAmoledColorScheme.surfaceContainerLowest == black,
        )
    }

    @Test
    fun `Jeder Akzent hat eigene Primary Farbe`() {
        val primaries = AccentColor.entries.map { accentPalettes.getValue(it).lightPrimary }.toSet()
        assertTrue(
            "Alle 6 Akzentfarben müssen unterschiedliche Primary-Farben haben",
            primaries.size == AccentColor.entries.size,
        )
    }

    // --- Akzent-Paletten × Design-Modi (WCAG AA) ---

    private val themeModes = listOf("Light", "Dark", "AMOLED")

    /**
     * Baut das Schema, das `VividTheme` für [accent] im Modus [mode] ausliefert
     * (derselbe Zweig wie dort: Light ersetzt nur die Primary-Familie, Dark und
     * AMOLED setzen die Dark-Familie über `withAccentDark`).
     */
    private fun schemeFor(accent: AccentColor, mode: String): ColorScheme {
        val palette = accentPalettes.getValue(accent)
        return when (mode) {
            "Light" -> VividLightColorScheme.copy(
                primary = palette.lightPrimary,
                onPrimary = palette.lightOnPrimary,
                primaryContainer = palette.lightPrimaryContainer,
                onPrimaryContainer = palette.lightOnPrimaryContainer,
            )
            "Dark" -> VividDarkColorScheme.withAccentDark(palette)
            else -> VividAmoledColorScheme.withAccentDark(palette)
        }
    }

    /**
     * Alle sechs Akzente müssen in allen drei Design-Modi WCAG AA halten:
     * `onPrimary` auf `primary` (gefüllte Buttons) und `onPrimaryContainer` auf
     * `primaryContainer` (Chips, Badges, Hinweisboxen) brauchen 4.5:1.
     *
     * Zusätzlich die akzentunabhängigen Neutralpaare, die jede Fläche tragen:
     * `onSurfaceVariant` auf `surface` (4.5:1 Sekundärtext) und `outline` auf
     * `background` (3:1, WCAG 1.4.11 für Fokusrahmen und Feldgrenzen — AMOLED
     * liegt mit 3.08:1 knapp über der Schwelle, Light mit 4.39:1).
     */
    @Test
    fun `Jeder Akzent haelt WCAG AA in Light, Dark und AMOLED`() {
        AccentColor.entries.forEach { accent ->
            themeModes.forEach { mode ->
                val scheme = schemeFor(accent, mode)
                assertContrast(
                    scheme.onPrimary,
                    scheme.primary,
                    4.5,
                    "$accent/$mode: onPrimary auf primary",
                )
                assertContrast(
                    scheme.onPrimaryContainer,
                    scheme.primaryContainer,
                    4.5,
                    "$accent/$mode: onPrimaryContainer auf primaryContainer",
                )
            }
        }

        // Akzentunabhängige Neutralpaare: einmal je Modus (der Akzent fasst nur
        // die Primary-Familie an).
        listOf(
            "Light" to VividLightColorScheme,
            "Dark" to VividDarkColorScheme,
            "AMOLED" to VividAmoledColorScheme,
        ).forEach { (mode, scheme) ->
            assertContrast(
                scheme.onSurfaceVariant,
                scheme.surface,
                4.5,
                "$mode: onSurfaceVariant auf surface",
            )
            assertContrast(
                scheme.outline,
                scheme.background,
                3.0,
                "$mode: outline auf background (WCAG 1.4.11)",
            )
        }
    }

    // --- Material 3 Surface-Container-Rampe ---

    /** Die fünf M3-Flächen-Rollen in der Reihenfolge Lowest → Highest. */
    private fun surfaceContainerRamp(scheme: ColorScheme): List<Pair<String, Color>> = listOf(
        "surfaceContainerLowest" to scheme.surfaceContainerLowest,
        "surfaceContainerLow" to scheme.surfaceContainerLow,
        "surfaceContainer" to scheme.surfaceContainer,
        "surfaceContainerHigh" to scheme.surfaceContainerHigh,
        "surfaceContainerHighest" to scheme.surfaceContainerHighest,
    )

    /**
     * Die Rampe muss monoton gestuft sein: im hellen Design wird sie von
     * Lowest (hellste Fläche) zu Highest (dunkelste) dunkler, im dunklen/AMOLED
     * Design umgekehrt. Fällt eine Rolle auf den Material-Default zurück, reißt
     * die Stufung (Default-Highest `#E6E0E9` ist z. B. heller als `#F3EDF7`).
     */
    @Test
    fun `surfaceContainer-Rollen sind in Light und Dark gestuft`() {
        listOf(
            "Light" to VividLightColorScheme,
            "Dark" to VividDarkColorScheme,
            "AMOLED" to VividAmoledColorScheme,
        ).forEach { (name, scheme) ->
            val ramp = surfaceContainerRamp(scheme)
            // Vorzeichen der Stufung: helles Design absteigend, dunkle aufsteigend.
            val descending = name == "Light"
            ramp.zipWithNext().forEach { (lower, higher) ->
                val lowerLuminance = lower.second.relativeLuminance()
                val higherLuminance = higher.second.relativeLuminance()
                val ordered = if (descending) {
                    lowerLuminance > higherLuminance
                } else {
                    lowerLuminance < higherLuminance
                }
                assertTrue(
                    "❌ $name: ${lower.first} (#${lower.second.toHexString()}) muss " +
                        (if (descending) "heller" else "dunkler") +
                        " als ${higher.first} (#${higher.second.toHexString()}) sein",
                    ordered,
                )
            }
        }
    }

    /**
     * Die Material-Defaults sind lavendelstichig (Blau ist der stärkste Kanal,
     * z. B. `#F3EDF7`), Vivids Neutrale sind grünstichig. Der Test hält die
     * Flächen-Rollen auf der Vivid-Ableitung fest.
     */
    @Test
    fun `surfaceContainer-Rollen bleiben Vivid-Neutral statt lavendelstichig`() {
        listOf(
            "Light" to VividLightColorScheme,
            "Dark" to VividDarkColorScheme,
            "AMOLED" to VividAmoledColorScheme,
        ).forEach { (name, scheme) ->
            surfaceContainerRamp(scheme).forEach { (role, color) ->
                assertTrue(
                    "❌ $name/$role ist lavendelstichig (#${color.toHexString()}): Vivids " +
                        "Neutrale haben Grün als stärksten Kanal",
                    color.green >= color.red && color.green >= color.blue,
                )
            }
        }
    }

    /**
     * Keine Flächen-Rolle darf einen Wert der Material-3-Baseline tragen. Die
     * Baseline sind die Default-Argumente von [lightColorScheme]/[darkColorScheme]
     * (`#F7F2FA`/`#F3EDF7`/`#E6E0E9` … bzw. `#1D1B20`/`#211F26`/`#36343B` …) und
     * wird hier gegen die Bibliothek selbst verglichen statt gegen abgetippte
     * Hex-Werte — so bleibt der Test auch nach einem material3-Update scharf.
     *
     * Positional je Rolle: `surfaceContainerLow` darf eine andere Baseline-Stufe
     * treffen (das wäre eine bewusste Design-Entscheidung), nur nicht die eigene
     * Default-Farbe, denn die bedeutet „Rolle nicht gesetzt“.
     */
    @Test
    fun `surfaceContainer-Rollen weichen von der Material-3-Baseline ab`() {
        listOf(
            Triple("Light", VividLightColorScheme, lightColorScheme()),
            Triple("Dark", VividDarkColorScheme, darkColorScheme()),
            Triple("AMOLED", VividAmoledColorScheme, darkColorScheme()),
        ).forEach { (name, scheme, baseline) ->
            surfaceContainerRamp(scheme)
                .zip(surfaceContainerRamp(baseline))
                .forEach { (vivid, materialDefault) ->
                    assertNotEquals(
                        "❌ $name/${vivid.first} traegt die Material-3-Baseline-Farbe " +
                            "#${materialDefault.second.toHexString()} — die Rolle ist nicht aus " +
                            "Vivids Neutralen abgeleitet",
                        materialDefault.second,
                        vivid.second,
                    )
                }
        }
    }

    // --- Weitere M3-Rollen (Grenzlinien, gedimmte/umgekehrte Flächen) ---

    /**
     * Die übrigen Rollen, die Material als lavendelstichige Defaults mitbringt
     * (`outlineVariant` #CAC4D0, `surfaceDim` #DED8E1, `inverse*` #313033 …).
     * `outlineVariant` zieht Divider und Chip-Ränder, `surfaceDim`/`surfaceBright`
     * die gedimmten/aufgehellten Extreme, `inverse*` Snackbar und Tooltip.
     */
    private fun edgeRoles(scheme: ColorScheme): List<Pair<String, Color>> = listOf(
        "outlineVariant" to scheme.outlineVariant,
        "surfaceDim" to scheme.surfaceDim,
        "surfaceBright" to scheme.surfaceBright,
        "inverseSurface" to scheme.inverseSurface,
        "inverseOnSurface" to scheme.inverseOnSurface,
        "inversePrimary" to scheme.inversePrimary,
    )

    /**
     * Keine dieser Rollen darf die Material-Baseline tragen — dieselbe Mechanik
     * wie beim `surfaceContainer`-Test: verglichen wird gegen
     * [lightColorScheme]/[darkColorScheme] selbst, damit ein material3-Update
     * den Test nicht still entwerten kann.
     */
    @Test
    fun `Weitere M3-Rollen weichen von der Material-3-Baseline ab`() {
        listOf(
            Triple("Light", VividLightColorScheme, lightColorScheme()),
            Triple("Dark", VividDarkColorScheme, darkColorScheme()),
            Triple("AMOLED", VividAmoledColorScheme, darkColorScheme()),
        ).forEach { (name, scheme, baseline) ->
            edgeRoles(scheme).zip(edgeRoles(baseline)).forEach { (vivid, materialDefault) ->
                assertNotEquals(
                    "❌ $name/${vivid.first} traegt die Material-3-Baseline-Farbe " +
                        "#${materialDefault.second.toHexString()} — die Rolle ist nicht aus " +
                        "Vivids Neutralen abgeleitet",
                    materialDefault.second,
                    vivid.second,
                )
            }
        }
    }

    /**
     * `Dim` liegt nicht über der Fläche, `Bright` nicht darunter (AMOLED: Dim
     * gleich der schwarzen Fläche). Damit bleibt die Rampe „gedimmt → Fläche →
     * aufgehellt“ in allen Modi monoton.
     */
    @Test
    fun `surfaceDim und surfaceBright liegen um die Flaeche`() {
        listOf(
            "Light" to VividLightColorScheme,
            "Dark" to VividDarkColorScheme,
            "AMOLED" to VividAmoledColorScheme,
        ).forEach { (name, scheme) ->
            val surface = scheme.surface.relativeLuminance()
            assertTrue(
                "❌ $name: surfaceDim (#${scheme.surfaceDim.toHexString()}) muss dunkler " +
                    "oder gleich surface (#${scheme.surface.toHexString()}) sein",
                scheme.surfaceDim.relativeLuminance() <= surface,
            )
            assertTrue(
                "❌ $name: surfaceBright (#${scheme.surfaceBright.toHexString()}) muss heller " +
                    "oder gleich surface (#${scheme.surface.toHexString()}) sein",
                scheme.surfaceBright.relativeLuminance() >= surface,
            )
        }
    }

    /**
     * Text auf der gedimmten Fläche und die umgekehrte Familie (Snackbar,
     * Tooltip) müssen WCAG AA halten; `inversePrimary` ist dort die
     * Aktionsfarbe (3:1 für Nicht-Text-Kontrast).
     */
    @Test
    fun `Dim- und Inverse-Flaechen halten WCAG AA`() {
        listOf(
            "Light" to VividLightColorScheme,
            "Dark" to VividDarkColorScheme,
            "AMOLED" to VividAmoledColorScheme,
        ).forEach { (name, scheme) ->
            assertContrast(
                scheme.onSurface,
                scheme.surfaceDim,
                4.5,
                "$name: onSurface auf surfaceDim",
            )
            assertContrast(
                scheme.inverseOnSurface,
                scheme.inverseSurface,
                4.5,
                "$name: inverseOnSurface auf inverseSurface",
            )
            assertContrast(
                scheme.inversePrimary,
                scheme.inverseSurface,
                3.0,
                "$name: inversePrimary auf inverseSurface (WCAG 1.4.11)",
            )
        }
    }

    // --- Accessibility Contrast Tests (Large Text 3:1) ---

    @Test
    fun `Light Theme Headline erfuellt WCAG AA Large Text`() {
        // Große Texte (≥18pt oder ≥14pt bold) benötigen nur 3:1 Kontrast
        val fg = VividLightColorScheme.onSurface
        val bg = VividLightColorScheme.surface
        assertContrast(fg, bg, 3.0, "Light: onSurface auf surface (Large Text)")
    }

    @Test
    fun `Dark Theme Headline erfuellt WCAG AA Large Text`() {
        val fg = VividDarkColorScheme.onSurface
        val bg = VividDarkColorScheme.surface
        assertContrast(fg, bg, 3.0, "Dark: onSurface auf surface (Large Text)")
    }

    @Test
    fun `Light Theme Primary Container erfuellt WCAG AA`() {
        val fg = VividLightColorScheme.onPrimaryContainer
        val bg = VividLightColorScheme.primaryContainer
        assertContrast(fg, bg, 3.0, "Light: onPrimaryContainer auf primaryContainer")
    }

    @Test
    fun `Dark Theme Primary Container erfuellt WCAG AA`() {
        val fg = VividDarkColorScheme.onPrimaryContainer
        val bg = VividDarkColorScheme.primaryContainer
        assertContrast(fg, bg, 3.0, "Dark: onPrimaryContainer auf primaryContainer")
    }

    // --- Color Scheme Completeness Tests ---

    @Test
    fun `Light Theme hat alle notwendigen Farben definiert`() {
        val scheme = VividLightColorScheme
        // Prüfe, dass alle kritischen Farben definiert sind (nicht default)
        assertTrue("Primary muss definiert sein", scheme.primary != Color.Unspecified)
        assertTrue("OnPrimary muss definiert sein", scheme.onPrimary != Color.Unspecified)
        assertTrue("Background muss definiert sein", scheme.background != Color.Unspecified)
        assertTrue("OnBackground muss definiert sein", scheme.onBackground != Color.Unspecified)
        assertTrue("Surface muss definiert sein", scheme.surface != Color.Unspecified)
        assertTrue("OnSurface muss definiert sein", scheme.onSurface != Color.Unspecified)
        assertTrue("Error muss definiert sein", scheme.error != Color.Unspecified)
        assertTrue("OnError muss definiert sein", scheme.onError != Color.Unspecified)
    }

    @Test
    fun `Dark Theme hat alle notwendigen Farben definiert`() {
        val scheme = VividDarkColorScheme
        assertTrue("Primary muss definiert sein", scheme.primary != Color.Unspecified)
        assertTrue("OnPrimary muss definiert sein", scheme.onPrimary != Color.Unspecified)
        assertTrue("Background muss definiert sein", scheme.background != Color.Unspecified)
        assertTrue("OnBackground muss definiert sein", scheme.onBackground != Color.Unspecified)
        assertTrue("Surface muss definiert sein", scheme.surface != Color.Unspecified)
        assertTrue("OnSurface muss definiert sein", scheme.onSurface != Color.Unspecified)
        assertTrue("Error muss definiert sein", scheme.error != Color.Unspecified)
        assertTrue("OnError muss definiert sein", scheme.onError != Color.Unspecified)
    }

    @Test
    fun `AMOLED Theme hat alle notwendigen Farben definiert`() {
        val scheme = VividAmoledColorScheme
        assertTrue("Primary muss definiert sein", scheme.primary != Color.Unspecified)
        assertTrue("OnPrimary muss definiert sein", scheme.onPrimary != Color.Unspecified)
        assertTrue("Background muss definiert sein", scheme.background != Color.Unspecified)
        assertTrue("OnBackground muss definiert sein", scheme.onBackground != Color.Unspecified)
        assertTrue("Surface muss definiert sein", scheme.surface != Color.Unspecified)
        assertTrue("OnSurface muss definiert sein", scheme.onSurface != Color.Unspecified)
    }
}
