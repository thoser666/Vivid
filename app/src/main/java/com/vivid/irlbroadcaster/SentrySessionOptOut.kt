package com.vivid.irlbroadcaster

import io.sentry.AsyncHttpTransportFactory
import io.sentry.Hint
import io.sentry.ITransportFactory
import io.sentry.RequestDetails
import io.sentry.SentryEnvelope
import io.sentry.SentryItemType
import io.sentry.SentryOptions
import io.sentry.transport.ITransport
import io.sentry.transport.RateLimiter

/**
 * Session-Zähler (Crash-freie Rate, ANR) sind eigene Sentry-Envelopes und
 * laufen weder durch [SentryOptions.BeforeSendCallback] noch durch
 * [SentryOptions.BeforeSendReplayCallback]. Der Opt-out-Toggle muss sie daher
 * auf der Transport-Ebene verwerfen, bevor sie das SDK verlassen.
 *
 * Pure Entscheidung über eine Envelope:
 *  - [sentryEnabled] = true  → alles wird durchgereicht
 *  - [sentryEnabled] = false → Envelopes mit mindestens einem Session-Item
 *    werden verworfen (kein Versand von Session-Zählern)
 */
internal fun isSentrySessionEnvelope(envelope: SentryEnvelope): Boolean =
    envelope.items.any { it.header.type == SentryItemType.Session }

internal fun shouldForwardSentryEnvelope(
    envelope: SentryEnvelope,
    sentryEnabled: Boolean,
): Boolean = sentryEnabled || !isSentrySessionEnvelope(envelope)

/**
 * Transport-Wrapper, der den Opt-out-Stand **live pro Envelope** liest.
 * Der eigentliche Transport wird nur für durchgelassene Envelopes aufgerufen;
 * Session-Envelopes erreichen bei deaktivierten Fehlerberichten weder Queue
 * noch Netzwerk.
 */
internal class SentryOptOutTransport(
    private val delegate: ITransport,
    private val isEnabled: () -> Boolean,
) : ITransport {

    override fun send(envelope: SentryEnvelope, hint: Hint) {
        if (shouldForwardSentryEnvelope(envelope, isEnabled())) {
            delegate.send(envelope, hint)
        }
    }

    override fun flush(timeoutMillis: Long) {
        delegate.flush(timeoutMillis)
    }

    override fun getRateLimiter(): RateLimiter? = delegate.getRateLimiter()

    override fun close(isRestarting: Boolean) {
        delegate.close(isRestarting)
    }

    override fun close() {
        delegate.close()
    }

    override fun isHealthy(): Boolean = delegate.isHealthy()
}

/**
 * Ersetzt den SDK-Transport ([AsyncHttpTransportFactory]) durch den
 * Opt-out-Wrapper. Wird in [VividApplication] in der
 * `SentryAndroid.init`-Konfiguration gesetzt, bevor der Sentry-Client den
 * Transport erzeugt.
 */
internal class SentryOptOutTransportFactory(
    private val isEnabled: () -> Boolean,
    private val delegate: ITransportFactory = AsyncHttpTransportFactory(),
) : ITransportFactory {

    override fun create(
        options: SentryOptions,
        requestDetails: RequestDetails,
    ): ITransport = SentryOptOutTransport(delegate.create(options, requestDetails), isEnabled)
}
