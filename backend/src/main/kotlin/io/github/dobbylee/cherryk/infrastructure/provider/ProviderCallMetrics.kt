package io.github.dobbylee.cherryk.infrastructure.provider

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer

/**
 * Times each provider attempt, retries included, because every attempt can be
 * billed. Tags must stay a small fixed set: never tag user ids, request
 * content, provider messages, or configured URLs.
 */
internal class ProviderCallMetrics(
    private val registry: MeterRegistry,
    private val provider: String,
    private val operation: String,
) {
    fun <T> record(
        outcomeOf: (RuntimeException) -> String,
        call: () -> T,
    ): T {
        val sample = Timer.start(registry)
        var outcome = "error"
        try {
            return call().also { outcome = "success" }
        } catch (exception: RuntimeException) {
            outcome = outcomeOf(exception)
            throw exception
        } finally {
            sample.stop(
                Timer
                    .builder("cherryk.provider.calls")
                    .tag("provider", provider)
                    .tag("operation", operation)
                    .tag("outcome", outcome)
                    .register(registry),
            )
        }
    }

    /** A counter rejects negative amounts, and metrics must never fail the call they describe. */
    fun recordTokens(
        model: String,
        type: String,
        tokens: Long,
    ) {
        registry
            .counter(
                "cherryk.provider.tokens",
                "provider",
                provider,
                "operation",
                operation,
                "model",
                model,
                "type",
                type,
            ).increment(tokens.coerceAtLeast(0).toDouble())
    }
}
