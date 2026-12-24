package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.application.usage.UsageFeature
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UsageMeteringConfigurationTest {
    @Test
    fun `rejects negative limits and accepts zero as disabled`() {
        assertFailsWith<IllegalArgumentException> {
            UsageMeteringProperties(dailyLimits = mapOf("ocr" to -1))
        }
        assertEquals(
            mapOf("ocr" to 0L),
            UsageMeteringProperties(dailyLimits = mapOf("ocr" to 0)).dailyLimits,
        )
    }

    @Test
    fun `rejects negative global budgets and accepts zero as fail-closed`() {
        assertFailsWith<IllegalArgumentException> {
            UsageMeteringProperties(globalDailyLimits = mapOf("correction" to -1))
        }
        val policy =
            UsageMeteringConfiguration().globalDailyUsageLimitPolicy(
                UsageMeteringProperties(globalDailyLimits = mapOf("ocr" to 0, "correction" to 500)),
            )
        assertEquals(0, policy.limitFor(UsageFeature.OCR))
        assertEquals(500, policy.limitFor(UsageFeature.CORRECTION))
        // Features without a configured budget are blocked.
        assertEquals(0, policy.limitFor(UsageFeature.SPEECH_TRANSCRIPTION))
    }

    @Test
    fun `rejects negative rate limits and blocks features without one`() {
        assertFailsWith<IllegalArgumentException> {
            UsageMeteringProperties(rateLimitsPerMinute = mapOf("ocr" to -1))
        }
        val policy =
            UsageMeteringConfiguration().usageRateLimitPolicy(
                UsageMeteringProperties(rateLimitsPerMinute = mapOf("correction" to 6)),
            )
        assertEquals(6, policy.requestsPerMinuteFor(UsageFeature.CORRECTION))
        assertEquals(0, policy.requestsPerMinuteFor(UsageFeature.OCR))
    }
}
