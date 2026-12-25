package io.github.dobbylee.cherryk.infrastructure.metrics

import io.github.dobbylee.cherryk.application.auth.RefreshOutcome
import io.github.dobbylee.cherryk.application.auth.RefreshOutcomes
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

enum class SignInOutcome {
    SUCCEEDED,

    /** The learner cancelled, or the callback did not belong to a login of this browser. */
    REJECTED,

    /** We or the provider failed. */
    FAILED,
}

/**
 * Counts sign-ins and refreshes by outcome only, never by user or device. Every series
 * is registered up front, so the first occurrence after a restart is an increase from zero.
 */
class AuthMetrics(
    registry: MeterRegistry,
) : RefreshOutcomes {
    private val signIns = SignInOutcome.entries.associateWith { registry.outcomeCounter("cherryk.auth.sign_in", it) }
    private val refreshes = RefreshOutcome.entries.associateWith { registry.outcomeCounter("cherryk.auth.refresh", it) }
    private val lastCleanup =
        AtomicLong().also {
            Gauge.builder("cherryk.auth.cleanup.last.success", it, AtomicLong::toDouble).baseUnit("seconds").register(registry)
        }
    private val unfinishedAccountsDeleted =
        Counter.builder("cherryk.auth.cleanup.unfinished.accounts").register(registry)

    fun record(outcome: SignInOutcome) = signIns.getValue(outcome).increment()

    override fun record(outcome: RefreshOutcome) = refreshes.getValue(outcome).increment()

    fun recordCleanup(at: Instant) = lastCleanup.set(at.epochSecond)

    fun recordUnfinishedAccountsDeleted(count: Int) = unfinishedAccountsDeleted.increment(count.toDouble())

    private fun MeterRegistry.outcomeCounter(
        name: String,
        outcome: Enum<*>,
    ): Counter = Counter.builder(name).tag("outcome", outcome.name.lowercase()).register(this)
}
