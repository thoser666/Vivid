package com.vivid.irlbroadcaster.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric-Compose-Tests für die Theme-Verdrahtung: [VividTheme] muss die in
 * `Theme.kt` abgeleiteten `surfaceContainer`-Rollen auch wirklich an
 * [MaterialTheme] ausliefern — im hellen, im dunklen und im AMOLED-Modus (der
 * `amoled = true` gewinnt, auch wenn `darkTheme` false ist).
 *
 * Warum zusätzlich zum Konstanten-Test in [DesignComplianceTest]: der prüft die
 * Palette, dieser hier den Weg durch den Composable. Ein vertauschtes Argument
 * oder ein zurückgefallener `when`-Zweig bliebe dort grün. Die Baseline-Werte
 * kommen aus [lightColorScheme]/[darkColorScheme] selbst, nicht aus
 * abgetippten Hex-Werten.
 *
 * Pinnt SDK 34 und die Plain-Application: die echte `VividApplication` startet
 * den Ktor-Remote-Control-Server auf einem festen Port, der unter parallelen
 * Robolectric-Workern kollidiert (gleiches Setup wie
 * `AboutScreenRobolectricTest`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VividThemeWiringTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** Rendert [VividTheme] mit dem gewählten Modus und liest das effektive Schema. */
    private fun themeScheme(darkTheme: Boolean, amoled: Boolean): ColorScheme {
        lateinit var captured: ColorScheme
        composeRule.setContent {
            VividTheme(darkTheme = darkTheme, amoled = amoled) {
                captured = MaterialTheme.colorScheme
            }
        }
        composeRule.waitForIdle()
        return captured
    }

    private fun assertRamp(expected: ColorScheme, actual: ColorScheme, baseline: ColorScheme) {
        assertEquals(expected.surfaceContainerLowest, actual.surfaceContainerLowest)
        assertEquals(expected.surfaceContainerLow, actual.surfaceContainerLow)
        assertEquals(expected.surfaceContainer, actual.surfaceContainer)
        assertEquals(expected.surfaceContainerHigh, actual.surfaceContainerHigh)
        assertEquals(expected.surfaceContainerHighest, actual.surfaceContainerHighest)
        // Und keine Rolle trägt die Baseline-Farbe (sonst kam der Wert nicht an).
        assertNotEquals(baseline.surfaceContainerLowest, actual.surfaceContainerLowest)
        assertNotEquals(baseline.surfaceContainerLow, actual.surfaceContainerLow)
        assertNotEquals(baseline.surfaceContainer, actual.surfaceContainer)
        assertNotEquals(baseline.surfaceContainerHigh, actual.surfaceContainerHigh)
        assertNotEquals(baseline.surfaceContainerHighest, actual.surfaceContainerHighest)
    }

    @Test
    fun `Light-Modus liefert die abgeleitete surfaceContainer-Rampe`() {
        val scheme = themeScheme(darkTheme = false, amoled = false)
        assertRamp(VividLightColorScheme, scheme, lightColorScheme())
    }

    @Test
    fun `Dark-Modus liefert die abgeleitete surfaceContainer-Rampe`() {
        val scheme = themeScheme(darkTheme = true, amoled = false)
        assertRamp(VividDarkColorScheme, scheme, darkColorScheme())
    }

    @Test
    fun `AMOLED gewinnt auch ohne darkTheme und liefert seine schwarze Rampe`() {
        // VividTheme prüft `amoled` VOR `darkTheme`; ein Aufruf mit amoled=true und
        // darkTheme=false darf trotzdem das schwarze Schema zeigen (Settings lösen
        // AMOLED unabhängig vom System-Dark-Mode auf).
        val scheme = themeScheme(darkTheme = false, amoled = true)
        assertRamp(VividAmoledColorScheme, scheme, darkColorScheme())
    }
}
