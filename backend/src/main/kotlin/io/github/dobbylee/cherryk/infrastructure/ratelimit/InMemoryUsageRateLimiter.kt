package io.github.dobbylee.cherryk.infrastructure.ratelimit

import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitPolicy
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitedException
import io.github.dobbylee.cherryk.application.usage.UsageRateLimiter
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil

/**
 * Per-user, per-feature token bucket kept in memory. CherryK runs a single
 * backend instance, so no shared store is needed; buckets reset on restart.
 *
 * Each bucket holds up to `requestsPerMinute` tokens and refills continuously
 * at the same rate per minute. Buckets that have refilled completely are
 * indistinguishable from new ones, so a periodic sweep drops them to keep
 * memory proportional to recently active users.
 */
class InMemoryUsageRateLimiter(
    private val policy: UsageRateLimitPolicy,
    private val clock: Clock,
) : UsageRateLimiter {
    private val buckets = ConcurrentHashMap<BucketKey, Bucket>()
    private val nextSweepAt = AtomicReference(clock.instant().plus(SWEEP_INTERVAL))

    override fun acquire(
        userId: Long,
        feature: UsageFeature,
    ) {
        val requestsPerMinute = policy.requestsPerMinuteFor(feature)
        if (requestsPerMinute <= 0) {
            throw UsageRateLimitedException(feature, retryAfterSeconds = SECONDS_PER_MINUTE)
        }
        val now = clock.instant()
        sweepIfDue(now)

        var retryAfterSeconds = 0L
        buckets.compute(BucketKey(userId, feature)) { _, current ->
            val tokens = current?.tokensAt(now, requestsPerMinute) ?: requestsPerMinute.toDouble()
            val updatedAt = if (current == null || now.isAfter(current.updatedAt)) now else current.updatedAt
            if (tokens >= 1.0) {
                retryAfterSeconds = 0
                Bucket(tokens = tokens - 1.0, updatedAt = updatedAt)
            } else {
                retryAfterSeconds =
                    maxOf(1L, ceil((1.0 - tokens) * SECONDS_PER_MINUTE / requestsPerMinute).toLong())
                Bucket(tokens = tokens, updatedAt = updatedAt)
            }
        }
        if (retryAfterSeconds > 0) {
            throw UsageRateLimitedException(feature, retryAfterSeconds)
        }
    }

    internal fun bucketCount(): Int = buckets.size

    private fun sweepIfDue(now: Instant) {
        val dueAt = nextSweepAt.get()
        if (now.isBefore(dueAt) || !nextSweepAt.compareAndSet(dueAt, now.plus(SWEEP_INTERVAL))) {
            return
        }
        // ConcurrentHashMap removes an entry only if it still maps to the
        // bucket that was tested, so a concurrent update is never discarded.
        buckets.entries.removeIf { (key, bucket) ->
            val requestsPerMinute = policy.requestsPerMinuteFor(key.feature)
            requestsPerMinute <= 0 || bucket.tokensAt(now, requestsPerMinute) >= requestsPerMinute
        }
    }

    private data class BucketKey(
        val userId: Long,
        val feature: UsageFeature,
    )

    private data class Bucket(
        val tokens: Double,
        val updatedAt: Instant,
    ) {
        fun tokensAt(
            now: Instant,
            requestsPerMinute: Long,
        ): Double {
            val elapsedNanos = Duration.between(updatedAt, now).toNanos().coerceAtLeast(0)
            val refill = elapsedNanos.toDouble() / NANOS_PER_MINUTE * requestsPerMinute
            return minOf(requestsPerMinute.toDouble(), tokens + refill)
        }
    }

    private companion object {
        val SWEEP_INTERVAL: Duration = Duration.ofMinutes(1)
        const val SECONDS_PER_MINUTE = 60L
        const val NANOS_PER_MINUTE = 60_000_000_000.0
    }
}
