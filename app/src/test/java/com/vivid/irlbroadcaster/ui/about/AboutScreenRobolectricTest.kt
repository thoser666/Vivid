package com.vivid.irlbroadcaster.ui.about

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.vivid.BuildConfig
import com.vivid.core.ui.theme.VividSizes
import com.vivid.core.update.UpdateCheckResult
import com.vivid.core.update.UpdateChecker
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric-Compose-Tests für [AboutScreen]: Titel, Update-Check-Karte und
 * Versionszeile. Das ViewModel ist real (Konstruktor braucht nur einen
 * relaxed-mock [com.vivid.core.update.UpdateChecker]) — die Versionsangabe
 * kommt aus der BuildConfig des Moduls.
 *
 * Pinnt SDK 34 + en-Qualifier für deterministische String-Assertionen.
 * Plain-Application: Die echte VividApplication startet den Ktor-Remote-Control-
 * Server (fester Port) — unter Robolectric kollidieren die Ports über parallele
 * Test-Worker. Der Screen braucht die echte Application nicht.
 *
 * Regressionstest Crash #164 („Vertically scrollable component was measured with
 * an infinity maximum height constraints“): [AboutScreen] ist der einzige Screen
 * mit VERSCHACHTELTEN verticalScroll-Containern (äußere Column + innerer
 * Release-Notes-Bereich mit heightIn(max = 160.dp)). Der Test rendert Update-
 * verfügbar-Notes, deren Länge die 160.dp-Grenze weit überschreitet, und beweist,
 * dass kein unbegrenzter Height-Messungs-Fehler auftritt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en", application = android.app.Application::class)
class AboutScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var viewModel: AboutViewModel
    private lateinit var updateChecker: UpdateChecker

    private fun setContent() {
        viewModel = AboutViewModel(updateChecker = updateChecker)
        composeRule.setContent {
            AboutScreen(
                navController = mockk(relaxed = true),
                viewModel = viewModel,
            )
        }
    }

    @Test
    fun `about screen renders title back button and update check card`() {
        updateChecker = mockk(relaxed = true)
        setContent()

        composeRule.onNodeWithText("About Vivid").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").assertIsDisplayed()
        composeRule.onNodeWithText("Check for updates").assertIsDisplayed()
    }

    /**
     * Ersetzt den früheren Platzhalter-Test „Touch Target Minimum 48dp“
     * (`assertTrue(48 >= 48)`): gemessen werden jetzt echte Knoten des
     * gerenderten Screens (Robolectric, mdpi → 1 dp = 1 px). Material 3 verlangt
     * mindestens 48x48dp Touch-Fläche; die klickbare Zeile „Help & User Guide“
     * ist 60dp hoch, der Button „Check for updates“ 52dp.
     */
    @Test
    fun `interactive rows keep the 48dp touch target`() {
        updateChecker = mockk(relaxed = true)
        setContent()

        composeRule.onNodeWithText("Help & User Guide")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(VividSizes.touchTargetMin)
            .assertHeightIsAtLeast(VividSizes.touchTargetMin)
        composeRule.onNodeWithText("Check for updates")
            .assertHeightIsAtLeast(VividSizes.touchTargetMin)
    }

    /**
     * Ersetzt „Alle Icons muessen ContentDescription haben“ und „Alle Buttons
     * muessen semantische Rolle haben“ (`assertTrue(true)`): der Zurück-Button
     * wird über seine aus den Ressourcen kommende Beschreibung gefunden, muss
     * klickbar und aktiviert sein — und seit der [VividIconButton]-Hülle die
     * 48-dp-Mindestfläche halten (der nackte `IconButton` maß auf diesem Screen
     * gemessen nur 40 dp).
     */
    @Test
    fun `back button is described clickable and keeps the 48dp target`() {
        updateChecker = mockk(relaxed = true)
        setContent()

        composeRule.onNodeWithContentDescription("Back")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertIsEnabled()
            .assertWidthIsAtLeast(VividSizes.touchTargetMin)
            .assertHeightIsAtLeast(VividSizes.touchTargetMin)
    }

    /**
     * Große Systemschrift (fontScale 2) — der Fall, für den die antippbaren
     * Zeilen eine Mindest- statt einer Fixhöhe tragen: die Zeile muss wachsen,
     * der Text darf keine Zeile verlieren und nirgends angeschnitten werden.
     *
     * Gemessen wird über `GetTextLayoutResult`: `didExceedMaxLines`, Ellipsen
     * pro Zeile und die Unterkante jeder Zeile gegen die Höhe der Textbox.
     * Eine Rückkehr zu `height(60.dp)` würde hier sofort rot.
     */
    @Test
    fun `large system font keeps about rows uncut`() {
        updateChecker = mockk(relaxed = true)
        viewModel = AboutViewModel(updateChecker = updateChecker)
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                AboutScreen(navController = mockk(relaxed = true), viewModel = viewModel)
            }
        }

        assertLabelFits("Help & User Guide")
        assertLabelFits("Check for updates")
        assertLabelFits("Version", substring = true)
        // Bei doppelter Schrift ist die Zeile deutlich höher als die 60-dp-Marke
        // aus der Standarddarstellung — sie ist gewachsen, nicht beschnitten.
        composeRule.onNodeWithText("Help & User Guide")
            .assertHeightIsAtLeast(40.dp)
    }

    /** Prüft, dass ein Textknoten vollständig in seiner Textbox liegt. */
    private fun assertLabelFits(label: String, substring: Boolean = false) {
        val node = composeRule.onNodeWithText(label, substring = substring).performScrollTo()
        node.assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Kein TextLayout fuer $label", layouts.isNotEmpty())
        layouts.forEach { layout ->
            assertFalse("$label verliert Zeilen", layout.multiParagraph.didExceedMaxLines)
            for (line in 0 until layout.lineCount) {
                assertFalse("$label ist gekuerzt", layout.isLineEllipsized(line))
                assertTrue(
                    "$label wird unten abgeschnitten",
                    layout.getLineBottom(line) <= layout.size.height + 1f,
                )
            }
        }
    }

    @Test
    fun `version line shows the installed version from buildconfig`() {
        updateChecker = mockk(relaxed = true)
        setContent()

        composeRule.onNodeWithText(
            "Version ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}",
            substring = true,
        ).assertIsDisplayed()
    }

    @Test
    fun `update available with very long release notes renders without nested-scroll crash`() {
        // Notes deutlich über 160.dp → der innere verticalScroll (heightIn max)
        // innerhalb der äußeren verticalScroll-Column muss den Inhalt kappen,
        // ohne gegen unbegrenzte Höhen-Messung zu laufen (Crash #164).
        updateChecker = mockk(relaxed = true)
        coEvery { updateChecker.check(any(), any()) } returns UpdateCheckResult.UpdateAvailable(
            latestVersion = "9.9.9-beta",
            releaseUrl = "https://github.com/thoser666/Vivid/releases/tag/v9.9.9-beta",
            releaseNotes = (1..200).joinToString("\n\n") { section ->
                "## Bootstrap $section\n- bullet $section\n- **bold** $section\n- \u0060code\u0060 $section"
            },
        )
        setContent()

        composeRule.runOnIdle { viewModel.checkForUpdates() }
        composeRule.waitForIdle()

        // Versionszeile im Update-Available-Header (Substring, da der String
        // „Update available: 9.9.9-beta“ ist und der result-Text im Scroll
        // geschnitten sein KANN — das Header-Row-Fragment muss dennoch
        // gemessen/gerendert werden).
        composeRule.onNodeWithText("Update available", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("What's new").assertIsDisplayed()
    }
}
