/**
 * Icon-Buttons mit garantiertem Touch-Ziel.
 *
 * `IconButton` misst in dieser material3-Version trotz
 * `minimumInteractiveComponentSize()` nur 40 dp (gemessen am Zurück-Button des
 * About-Screens) — unter der M3-/WCAG-2.5.8-Untergrenze von 48 dp. Für eine
 * IRL-App zählt das doppelt: einhändig, mit Handschuhen, bei Sonnenlicht.
 *
 * Die Hüllen legen [VividSizes.touchTargetMin] als Mindestgröße auf denselben
 * Modifier, den der Screen übergibt; die 24-dp-Icons bleiben unverändert, die
 * Fläche wächst nach außen. Nebeneffekt: `Row`/`TopAppBar`-Layouts bekommen
 * automatisch 48 dp hohe Zeilen, ohne dass jeder Screen das Maß wiederholt.
 *
 * Drei Varianten, weil Material drei Icon-Button-Familien kennt: Standard,
 * gefüllt und tonal gefüllt. Alle drei teilten sich vorher dieselben 40 dp.
 */
package com.vivid.core.ui.components

import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.vivid.core.ui.theme.VividSizes

/** Standard-Icon-Button auf Mindestgröße; Inhalt frei wählbar. */
@Composable
fun VividIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.touchTarget(),
        enabled = enabled,
        colors = colors,
        content = content,
    )
}

/** Standard-Icon-Button auf Mindestgröße mit genau einem Icon. */
@Composable
fun VividIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
) {
    VividIconButton(onClick = onClick, modifier = modifier, enabled = enabled, colors = colors) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = tint)
    }
}

/** Gefüllter Icon-Button (eine primäre Aktion pro Fläche) auf Mindestgröße. */
@Composable
fun VividFilledIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.filledIconButtonColors(),
    content: @Composable () -> Unit,
) {
    FilledIconButton(
        onClick = onClick,
        modifier = modifier.touchTarget(),
        enabled = enabled,
        colors = colors,
        content = content,
    )
}

/** Tonal gefüllter Icon-Button (sekundäre Aktion) auf Mindestgröße. */
@Composable
fun VividFilledTonalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(),
    content: @Composable () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = modifier.touchTarget(),
        enabled = enabled,
        colors = colors,
        content = content,
    )
}

/** Mindest-Touch-Ziel als Modifier — eine Definition für alle drei Varianten. */
private fun Modifier.touchTarget(): Modifier =
    sizeIn(minWidth = VividSizes.touchTargetMin, minHeight = VividSizes.touchTargetMin)
