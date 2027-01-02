package com.vivid.feature.streaming.compositor.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppCueSourceTest {

    @Test
    fun `returns loaded cue samples`() {
        val samples = shortArrayOf(1, 2, 3, 4)
        val source = AppCueSource({ samples })
        assertEquals(samples, source.load(0))
    }

    @Test
    fun `missing or empty cue returns null`() {
        assertNull(AppCueSource({ null }).load(1))
        assertNull(AppCueSource({ ShortArray(0) }).load(1))
    }

    @Test
    fun `loader failure is reported once and returns null`() {
        val failures = mutableListOf<Exception>()
        val source = AppCueSource({ throw IllegalStateException("missing asset") }, onError = { failures += it })
        assertNull(source.load(2))
        assertEquals(1, failures.size)
        assertTrue(failures.single().message.orEmpty().contains("missing asset"))
    }
}
