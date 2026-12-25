package io.github.dobbylee.cherryk.infrastructure.metrics

import io.github.dobbylee.cherryk.application.usage.UsageCapacityReachedException
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageLimitExceededException
import io.github.dobbylee.cherryk.application.usage.UsageQuota
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitedException
import io.github.dobbylee.cherryk.application.usage.UsageRateLimiter
import io.github.dobbylee.cherryk.application.usage.UsageReservation
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry

/**
 * Counts metered requests rejected before a provider call. Every series is
 * registered up front so the first rejection after a restart is an increase
 * from zero rather than a new series, which rate-based alerts would miss.
 */
class UsageRejectionMetrics(
    registry: MeterRegistry,
) {
    private val counters =
        UsageFeature.entries.associateWith { feature ->
            UsageRejectionReason.entries.associateWith { reason ->
                Counter
                    .builder("cherryk.usage.rejections")
                    .tag("feature", feature.databaseValue)
                    .tag("reason", reason.tagValue)
                    .register(registry)
            }
        }

    fun record(
        feature: UsageFeature,
        reason: UsageRejectionReason,
    ) {
        counters.getValue(feature).getValue(reason).increment()
    }
}

enum class UsageRejectionReason(
    val tagValue: String,
) {
    RATE_LIMITED("rate_limited"),
    DAILY_LIMIT("daily_limit_reached"),
    GLOBAL_CAPACITY("usage_capacity_reached"),
}

class MeteredUsageRateLimiter(
    private val delegate: UsageRateLimiter,
    private val metrics: UsageRejectionMetrics,
) : UsageRateLimiter {
    override fun acquire(
        userId: Long,
        feature: UsageFeature,
    ) {
        try {
            delegate.acquire(userId, feature)
        } catch (exception: UsageRateLimitedException) {
            metrics.record(feature, UsageRejectionReason.RATE_LIMITED)
            throw exception
        }
    }
}

/** Wraps the transactional quota service, so a rejection is counted after its rollback. */
class MeteredUsageQuota(
    private val delegate: UsageQuota,
    private val metrics: UsageRejectionMetrics,
) : UsageQuota {
    override fun reserve(
        userId: Long,
        feature: UsageFeature,
        units: Long,
    ): UsageReservation =
        try {
            delegate.reserve(userId, feature, units)
        } catch (exception: UsageLimitExceededException) {
            metrics.record(feature, UsageRejectionReason.DAILY_LIMIT)
            throw exception
        } catch (exception: UsageCapacityReachedException) {
            metrics.record(feature, UsageRejectionReason.GLOBAL_CAPACITY)
            throw exception
        }

    override fun commit(reservation: UsageReservation) = delegate.commit(reservation)

    override fun release(reservation: UsageReservation) = delegate.release(reservation)
}
