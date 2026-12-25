package io.github.dobbylee.cherryk.infrastructure.errortracking

import io.sentry.Hint
import io.sentry.SentryEnvelope
import io.sentry.SentryEnvelopeHeader
import io.sentry.SentryItemType
import io.sentry.transport.ITransport

/**
 * Lets only error events leave the process. The SDK options that disable logs,
 * metrics, and sessions stop automatic collection but not direct SDK calls,
 * and none of those items pass through the event allowlist.
 */
internal class EventOnlyTransport(
    private val delegate: ITransport,
) : ITransport by delegate {
    override fun send(
        envelope: SentryEnvelope,
        hint: Hint,
    ) {
        val events = envelope.items.filter { it.header.type == SentryItemType.Event }
        if (events.isEmpty()) {
            return
        }
        // The new header leaves out the trace context, which can name a user or transaction.
        val header = SentryEnvelopeHeader(envelope.header.eventId, envelope.header.sdkVersion)
        delegate.send(SentryEnvelope(header, events), hint)
    }
}
