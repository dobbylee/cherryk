package io.github.dobbylee.cherryk.infrastructure.ratelimit

import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitPolicy
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitedException
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class InMemoryUsageRateLimiterTest {
    private val clock = MutableClock(Instant.parse("2026-07-25T00:00:00Z"))

    @Test
    fun `allows a burst up to the per-minute limit then refills over time`() {
        val limiter = InMemoryUsageRateLimiter(UsageRateLimitPolicy { 6 }, clock)

        repeat(6) { limiter.acquire(7, UsageFeature.CORRECTION) }
        val rejected =
            assertFailsWith<UsageRateLimitedException> {
                limiter.acquire(7, UsageFeature.CORRECTION)
            }
        assertEquals("rate_limited", rejected.code)
        assertEquals(10, rejected.retryAfterSeconds)

        clock.advance(Duration.ofSeconds(4))
        assertEquals(
            6,
            assertFailsWith<UsageRateLimitedException> {
                limiter.acquire(7, UsageFeature.CORRECTION)
            }.retryAfterSeconds,
        )

        clock.advance(Duration.ofSeconds(6))
        limiter.acquire(7, UsageFeature.CORRECTION)
        assertFailsWith<UsageRateLimitedException> {
            limiter.acquire(7, UsageFeature.CORRECTION)
        }
    }

    @Test
    fun `buckets are isolated per user and per feature`() {
        val limiter = InMemoryUsageRateLimiter(UsageRateLimitPolicy { 1 }, clock)

        limiter.acquire(7, UsageFeature.CORRECTION)
        limiter.acquire(8, UsageFeature.CORRECTION)
        limiter.acquire(7, UsageFeature.OCR)

        assertFailsWith<UsageRateLimitedException> {
            limiter.acquire(7, UsageFeature.CORRECTION)
        }
        assertEquals(60, assertFailsWith<UsageRateLimitedException> { limiter.acquire(7, UsageFeature.OCR) }.retryAfterSeconds)
    }

    @Test
    fun `non-positive limit blocks the feature`() {
        val limiter = InMemoryUsageRateLimiter(UsageRateLimitPolicy { 0 }, clock)

        val rejected =
            assertFailsWith<UsageRateLimitedException> {
                limiter.acquire(7, UsageFeature.OCR)
            }
        assertEquals(60, rejected.retryAfterSeconds)
        assertEquals(0, limiter.bucketCount())
    }

    @Test
    fun `a clock moving backwards does not grant extra tokens`() {
        val limiter = InMemoryUsageRateLimiter(UsageRateLimitPolicy { 1 }, clock)

        limiter.acquire(7, UsageFeature.CORRECTION)
        clock.advance(Duration.ofSeconds(-30))
        assertFailsWith<UsageRateLimitedException> { limiter.acquire(7, UsageFeature.CORRECTION) }
        clock.advance(Duration.ofSeconds(30))
        assertFailsWith<UsageRateLimitedException> { limiter.acquire(7, UsageFeature.CORRECTION) }
        clock.advance(Duration.ofSeconds(60))
        limiter.acquire(7, UsageFeature.CORRECTION)
    }

    @Test
    fun `sweep drops fully refilled buckets and keeps recently used ones`() {
        val limiter = InMemoryUsageRateLimiter(UsageRateLimitPolicy { 6 }, clock)
        (1L..100L).forEach { limiter.acquire(it, UsageFeature.CORRECTION) }
        assertEquals(100, limiter.bucketCount())

        // Sweep is due after one minute; user 1 drained more recently and
        // stays partially empty, every other bucket has refilled completely.
        clock.advance(Duration.ofSeconds(50))
        repeat(6) { limiter.acquire(1, UsageFeature.CORRECTION) }
        clock.advance(Duration.ofSeconds(11))
        limiter.acquire(101, UsageFeature.OCR)

        assertEquals(2, limiter.bucketCount())
        // The surviving bucket still enforces its remaining state.
        limiter.acquire(1, UsageFeature.CORRECTION)
        assertFailsWith<UsageRateLimitedException> { limiter.acquire(1, UsageFeature.CORRECTION) }

        clock.advance(Duration.ofMinutes(5))
        limiter.acquire(202, UsageFeature.OCR)
        assertEquals(1, limiter.bucketCount())
    }

    @Test
    fun `concurrent requests never exceed the bucket capacity`() {
        val limiter = InMemoryUsageRateLimiter(UsageRateLimitPolicy { 6 }, clock)
        val threads = 32
        val executor = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val start = CountDownLatch(1)
        try {
            val futures =
                (1..threads).map {
                    executor.submit<Boolean> {
                        ready.countDown()
                        start.await()
                        runCatching { limiter.acquire(7, UsageFeature.CORRECTION) }.isSuccess
                    }
                }
            ready.await()
            start.countDown()
            assertEquals(6, futures.count { it.get() })
        } finally {
            executor.shutdownNow()
        }
    }
}

private class MutableClock(
    @Volatile private var now: Instant,
) : Clock() {
    fun advance(duration: Duration) {
        now = now.plus(duration)
    }

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = now
}
