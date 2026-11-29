package com.vivid.core.ui.theme

import androidx.compose.ui.unit.dp

/**
 * Abstands-Tokens der Vivid-Oberfläche (4-dp-Basis).
 *
 * Der Name trägt das Vielfache der Basis: `x2` = 8 dp, `x4` = 16 dp, `x6` = 24 dp.
 * Werte zwischen zwei Stufen behalten ihre Pixel und heißen `x05`, `x15`, `x25`,
 * `x35` (2/6/10/14 dp) — die Feinabstufung für kompakte Chips und dichte Listen.
 *
 * Warum überhaupt Tokens: vor dieser Datei lagen die Abstände als Zahlen direkt
 * in den Screens (283 `…dp`-Literale in `app` und den Feature-Modulen), jede
 * Anpassung war eine Suche über 28 Dateien und ein 4-dp-Raster war nicht
 * erkennbar. Neue Abstände kommen aus dieser Skala; ein Wert außerhalb der Skala
 * ist eine bewusste Entscheidung und gehört als benannte Konstante in den Screen.
 *
 * Nicht hier: Layout-Geometrie einzelner Screens (Breakpoints, Canvas-Größen,
 * Listenspalten). Das sind Maße eines Screens, keine Design-Tokens — sie stehen
 * als benannte `private val` in ihrer Datei.
 */
object VividSpacing {
    /** 2 dp — halbe Basis, für Trennungen und dichte Zeilen. */
    val x05 = 2.dp

    /** 4 dp — kleinster eigenständiger Abstand (Icon zu Label). */
    val x1 = 4.dp

    /** 6 dp — 1,5 × Basis. */
    val x15 = 6.dp

    /** 8 dp — Standardabstand zwischen verwandten Elementen. */
    val x2 = 8.dp

    /** 10 dp — 2,5 × Basis. */
    val x25 = 10.dp

    /** 12 dp — Abstand zwischen Gruppen (Chips, Karten-Innenleben). */
    val x3 = 12.dp

    /** 14 dp — 3,5 × Basis. */
    val x35 = 14.dp

    /** 16 dp — Standard-Rand eines Screens. */
    val x4 = 16.dp

    /** 20 dp — 5 × Basis. */
    val x5 = 20.dp

    /** 24 dp — Abstand zwischen Abschnitten. */
    val x6 = 24.dp

    /** 32 dp — großer Abschnittsabstand, Rand leerer Zustände. */
    val x8 = 32.dp
}

/**
 * Größen-Tokens: die Maße, die kein Abstand sind.
 *
 * [touchTargetMin] ist die Material-3-Untergrenze für interaktive Flächen — als
 * Token, damit Screens und Tests denselben Wert benutzen.
 */
object VividSizes {
    /** 48 dp — Mindestgröße einer Touch-Fläche (Material 3, WCAG 2.5.8). */
    val touchTargetMin = 48.dp

    /** 1 dp — Rahmen von Feldern, Chips und Trennlinien. */
    val border = 1.dp

    /** 0,5 dp — Haarlinie für Canvas-Striche (nur bei hoher Dichte sichtbar). */
    val hairline = 0.5.dp

    /** 16 dp — kleines Icon (Badge, Inline-Hinweis). */
    val iconXs = 16.dp

    /** 18 dp — Icon in Textzeilen und Statusanzeigen. */
    val iconSm = 18.dp

    /** 24 dp — Standard-Icon. */
    val icon = 24.dp

    /** 32 dp — großes Icon (leere Zustände, Kachel-Kopf). */
    val iconLg = 32.dp
}

/**
 * Ecken-Radien. Material 3 deckt 8/12/16 dp über `MaterialTheme.shapes` ab; die
 * Tokens hier halten zusätzlich die kleinen Radien (2/4 dp für Badges) und den
 * 24-dp-Wert für runde Karten fest.
 */
object VividRadius {
    /** 2 dp — Badge, Emote-Hintergrund. */
    val xs = 2.dp

    /** 4 dp — kleiner Chip. */
    val sm = 4.dp

    /** 8 dp — Feld, kleiner Button. */
    val md = 8.dp

    /** 12 dp — Karte, Dialog-Innenfläche. */
    val lg = 12.dp

    /** 16 dp — große Karte, Sheet-Ecke. */
    val xl = 16.dp

    /** 24 dp — betonte Karte, Panel. */
    val xxl = 24.dp
}
