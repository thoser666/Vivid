package com.vivid.irlbroadcaster

import io.sentry.Hint
import io.sentry.ITransportFactory
import io.sentry.JsonSerializer
import io.sentry.RequestDetails
import io.sentry.SentryEnvelope
import io.sentry.SentryEvent
import io.sentry.SentryItemType
import io.sentry.SentryOptions
import io.sentry.SentryReplayEvent
import io.sentry.Session
import io.sentry.transport.ITransport
import io.sentry.transport.RateLimiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SentryOptOutTest {

    // --- Pure Entscheidung (kein Sentry-Import nötig) ---

    @Test
    fun `event is kept unchanged when reporting is enabled`() {
        val event = Any()
        assertSame(event, applySentryOptOut(event, sentryEnabled = true))
    }

    @Test
    fun `event is dropped when reporting is disabled`() {
        assertNull(applySentryOptOut(Any(), sentryEnabled = false))
    }

    @Test
    fun `opt-out decision is independent of the event type`() {
        // Typ-Generizität: die Entscheidung gilt für jedes Event-Objekt,
        // nicht nur für konkrete Sentry-Klassen.
        val event = "crash-payload"
        assertSame(event, applySentryOptOut(event, sentryEnabled = true))
        assertNull(applySentryOptOut(event, sentryEnabled = false))
    }

    // --- beforeSend-Callback-Verkabelung (exakt die Fabrik von VividApplication) ---

    private val hint = Hint()

    @Test
    fun `beforeSend passes a real SentryEvent through when enabled`() {
        val event = SentryEvent()
        val callback = sentryBeforeSendCallback { true }

        assertSame(event, callback.execute(event, hint))
    }

    @Test
    fun `beforeSend returns null and drops a real SentryEvent when disabled`() {
        val event = SentryEvent()
        val callback = sentryBeforeSendCallback { false }

        assertNull(callback.execute(event, hint))
    }

    @Test
    fun `beforeSend reads the toggle live on every event not at init time`() {
        var enabled = true
        val callback = sentryBeforeSendCallback { enabled }
        val event = SentryEvent()

        assertSame(event, callback.execute(event, hint))

        // Toggle wird zur Laufzeit umgeschaltet — der nächste Aufruf verwirft sofort,
        // ohne dass der Callback neu registriert werden müsste.
        enabled = false
        assertNull(callback.execute(event, hint))
    }

    // --- App-Tags (kontextuelle Build-Kennzeichnung für Sentry-Events) ---

    @Test
    fun `app tags map every attribute to its stable Sentry tag key`() {
        val tags = SentryAppTags("standard", 5192, "v0.5.19-beta").toSentryTags()

        assertEquals(3, tags.size)
        assertEquals("standard", tags["app.flavor"])
        assertEquals("5192", tags["app.version_code"])
        assertEquals("v0.5.19-beta", tags["app.version_name"])
    }

    @Test
    fun `app tags are never empty and all keys are present across builds`() {
        val tags = SentryAppTags("foss", 1000, "1.0").toSentryTags()

        assertFalse(tags.values.any { it.isEmpty() })
        assertEquals(setOf("app.flavor", "app.version_code", "app.version_name"), tags.keys)
    }

    // --- beforeSendReplay-Verkabelung (Replay-Envelopes folgen demselben Opt-out) ---

    @Test
    fun `beforeSendReplay passes a real replay through when enabled`() {
        val event = SentryReplayEvent()
        val callback = sentryBeforeSendReplayCallback { true }

        assertSame(event, callback.execute(event, hint))
    }

    @Test
    fun `beforeSendReplay returns null and drops a real replay when disabled`() {
        val event = SentryReplayEvent()
        val callback = sentryBeforeSendReplayCallback { false }

        assertNull(callback.execute(event, hint))
    }

    // --- Session-Opt-out auf Transport-Ebene (echte Sentry-Envelopes) ---

    private val serializer = JsonSerializer(SentryOptions())

    private fun sessionEnvelope(): SentryEnvelope {
        val session = Session("distinct-id", null, "production", "com.vivid@0.5.51-beta+5512")
        return SentryEnvelope.from(serializer, session, null)
    }

    private fun eventEnvelope(): SentryEnvelope =
        SentryEnvelope.from(serializer, SentryEvent(), null)

    private class RecordingTransport : ITransport {
        val envelopes = mutableListOf<SentryEnvelope>()
        var flushCalls = 0
        var closeCalls = 0
        var healthy = true

        override fun send(envelope: SentryEnvelope, hint: Hint) {
            envelopes += envelope
        }

        override fun flush(timeoutMillis: Long) {
            flushCalls++
        }

        override fun getRateLimiter(): RateLimiter? = null

        override fun close(isRestarting: Boolean) {
            closeCalls++
        }

        override fun close() {
            closeCalls++
        }

        override fun isHealthy(): Boolean = healthy
    }

    @Test
    fun `session envelope is detected as session and event envelope is not`() {
        val session = sessionEnvelope()
        val event = eventEnvelope()

        assertTrue(isSentrySessionEnvelope(session))
        assertTrue(session.items.any { it.header.type == SentryItemType.Session })
        assertFalse(isSentrySessionEnvelope(event))
    }

    @Test
    fun `session envelope is forwarded when reporting is enabled`() {
        val delegate = RecordingTransport()
        val transport = SentryOptOutTransport(delegate) { true }
        val envelope = sessionEnvelope()

        transport.send(envelope, hint)

        assertEquals(listOf(envelope), delegate.envelopes)
    }

    @Test
    fun `session envelope is dropped when reporting is disabled`() {
        val delegate = RecordingTransport()
        val transport = SentryOptOutTransport(delegate) { false }

        transport.send(sessionEnvelope(), hint)

        assertTrue(delegate.envelopes.isEmpty())
    }

    @Test
    fun `transport reads the toggle live on every envelope`() {
        var enabled = true
        val delegate = RecordingTransport()
        val transport = SentryOptOutTransport(delegate) { enabled }
        val first = sessionEnvelope()
        val second = sessionEnvelope()

        transport.send(first, hint)
        enabled = false
        transport.send(second, hint)
        enabled = true
        transport.send(second, hint)

        assertEquals(listOf(first, second), delegate.envelopes)
    }

    @Test
    fun `transport forwards non-session envelopes even when reporting is disabled`() {
        val delegate = RecordingTransport()
        val transport = SentryOptOutTransport(delegate) { false }
        val envelope = eventEnvelope()

        transport.send(envelope, hint)

        // Events filtert beforeSend; der Transport-Wrapper ist nur für Sessions zuständig.
        assertEquals(listOf(envelope), delegate.envelopes)
    }

    @Test
    fun `transport forwards lifecycle calls to the delegate`() {
        val delegate = RecordingTransport()
        val transport = SentryOptOutTransport(delegate) { true }

        transport.flush(123L)
        transport.close(true)

        assertEquals(1, delegate.flushCalls)
        assertEquals(1, delegate.closeCalls)
        assertNull(transport.getRateLimiter())
        assertTrue(transport.isHealthy())
        delegate.healthy = false
        assertFalse(transport.isHealthy())
    }

    @Test
    fun `factory wraps the delegate transport and applies the opt-out`() {
        val created = RecordingTransport()
        val delegateFactory = object : ITransportFactory {
            override fun create(options: SentryOptions, requestDetails: RequestDetails): ITransport =
                created
        }
        var enabled = false
        val factory = SentryOptOutTransportFactory({ enabled }, delegateFactory)
        val options = SentryOptions()
        val requestDetails = RequestDetails("https://example.invalid", emptyMap())
        val transport = factory.create(options, requestDetails)

        transport.send(sessionEnvelope(), hint)
        assertTrue(created.envelopes.isEmpty())

        enabled = true
        val session = sessionEnvelope()
        transport.send(session, hint)
        assertEquals(listOf(session), created.envelopes)
    }
}
