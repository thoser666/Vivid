package com.vivid.feature.widget

import android.speech.RecognizerIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidSpeechToTextEngineTest {

    @Test
    fun `recognition intent pins the device language tag`() {
        val intent = AndroidSpeechToTextEngine.speechRecognitionIntent(Locale.forLanguageTag("es-MX"))

        assertEquals("es-MX", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertEquals(
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL),
        )
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        assertEquals(1, intent.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0))
    }

    @Test
    fun `region-less locale keeps its bare language tag`() {
        val intent = AndroidSpeechToTextEngine.speechRecognitionIntent(Locale.GERMAN)

        assertEquals("de", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }
}
