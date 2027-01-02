package com.vivid.feature.streaming.compositor.audio

import timber.log.Timber

/**
 * Loads app cue PCM16 stereo frames (32 kHz) for the CUES bus. A missing or
 * unreadable cue logs and returns null so the bus sends silence.
 */
internal class AppCueSource(
    private val loader: (Int) -> ShortArray?,
    private val onError: (Exception) -> Unit = { Timber.w(it, "Could not load app cue; sending silence") },
) {
    fun load(index: Int): ShortArray? = try {
        loader(index)?.takeIf { it.isNotEmpty() }
    } catch (error: Exception) {
        onError(error)
        null
    }
}
