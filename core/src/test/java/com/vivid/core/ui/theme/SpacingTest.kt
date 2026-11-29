package com.vivid.core.ui.theme

import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Hält die Token-Skala aus [VividSpacing]/[VividSizes]/[VividRadius] fest.
 *
 * Die Screens hängen an diesen Werten: eine versehentliche Änderung (8 dp → 6 dp
 * an `x2`) verschiebt dutzende Abstände, ohne dass irgendein Screen-Test rot
 * wird. Der Test prüft deshalb die benannten Stufen, die strenge Aufsteigung und
 * die Material-Untergrenze für Touch-Flächen.
 */
class SpacingTest {

    @Test
    fun `Hauptstufen folgen der 4-dp-Basis`() {
        assertEquals(4.dp, VividSpacing.x1)
        assertEquals(8.dp, VividSpacing.x2)
        assertEquals(12.dp, VividSpacing.x3)
        assertEquals(16.dp, VividSpacing.x4)
        assertEquals(24.dp, VividSpacing.x6)
        assertEquals(32.dp, VividSpacing.x8)
    }

    @Test
    fun `Halbschritte liegen zwischen zwei Hauptstufen`() {
        assertEquals(2.dp, VividSpacing.x05)
        assertEquals(6.dp, VividSpacing.x15)
        assertEquals(10.dp, VividSpacing.x25)
        assertEquals(14.dp, VividSpacing.x35)
        assertEquals(20.dp, VividSpacing.x5)
    }

    @Test
    fun `Abstands-Skala ist streng aufsteigend`() {
        val scale = listOf(
            VividSpacing.x05, VividSpacing.x1, VividSpacing.x15, VividSpacing.x2,
            VividSpacing.x25, VividSpacing.x3, VividSpacing.x35, VividSpacing.x4,
            VividSpacing.x5, VividSpacing.x6, VividSpacing.x8,
        )
        scale.zipWithNext().forEach { (small, large) ->
            assertTrue(small < large, "Skala muss aufsteigen, sonst: $small >= $large")
        }
    }

    @Test
    fun `Touch-Flaeche entspricht der Material-3-Untergrenze`() {
        assertEquals(48.dp, VividSizes.touchTargetMin)
        assertTrue(
            VividSizes.touchTargetMin > VividSpacing.x8,
            "Das Touch-Ziel muss über der größten Abstandsstufe liegen",
        )
    }

    @Test
    fun `Icon-Groessen und Radien steigen an`() {
        val icons = listOf(VividSizes.iconXs, VividSizes.iconSm, VividSizes.icon, VividSizes.iconLg)
        icons.zipWithNext().forEach { (small, large) ->
            assertTrue(small < large, "Icon-Größen müssen aufsteigen: $small >= $large")
        }
        val radii = listOf(VividRadius.xs, VividRadius.sm, VividRadius.md, VividRadius.lg, VividRadius.xl, VividRadius.xxl)
        radii.zipWithNext().forEach { (small, large) ->
            assertTrue(small < large, "Radien müssen aufsteigen: $small >= $large")
        }
        assertEquals(0.5.dp, VividSizes.hairline)
        assertEquals(1.dp, VividSizes.border)
    }
}
