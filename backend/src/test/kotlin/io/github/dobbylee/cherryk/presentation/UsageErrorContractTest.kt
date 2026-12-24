package io.github.dobbylee.cherryk.presentation

import io.github.dobbylee.cherryk.application.usage.UsageCapacityReachedException
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageLimitExceededException
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitedException
import io.github.dobbylee.cherryk.presentation.correction.CorrectionExceptionHandler
import io.github.dobbylee.cherryk.presentation.ocr.OcrExceptionHandler
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UsageErrorContractTest {
    private val objectMapper = jacksonObjectMapper()
    private val fixtures =
        ClassPathResource("usage-errors.json").inputStream.use(objectMapper::readTree)
    private val correctionHandler = CorrectionExceptionHandler()
    private val ocrHandler = OcrExceptionHandler()

    @Test
    fun `daily limit response matches the shared fixture`() {
        val exception = UsageLimitExceededException(UsageFeature.CORRECTION)

        assertMatches("dailyLimitReached", correctionHandler.usageLimitExceeded(exception))
        assertEquals(429, ocrHandler.usageLimitExceeded(exception).statusCode.value())
    }

    @Test
    fun `service capacity response matches the shared fixture with Retry-After`() {
        val exception = UsageCapacityReachedException(UsageFeature.CORRECTION, retryAfterSeconds = 120)

        val response = correctionHandler.usageCapacityReached(exception)
        assertMatches("usageCapacityReached", response)
        assertEquals("120", response.headers.getFirst(HttpHeaders.RETRY_AFTER))

        val ocrResponse =
            ocrHandler.usageCapacityReached(UsageCapacityReachedException(UsageFeature.OCR, 7))
        assertEquals(503, ocrResponse.statusCode.value())
        assertEquals("7", ocrResponse.headers.getFirst(HttpHeaders.RETRY_AFTER))
        assertEquals("usage_capacity_reached", ocrResponse.body?.error?.code)
    }

    @Test
    fun `rate limit response matches the shared fixture with Retry-After`() {
        val response =
            correctionHandler.usageRateLimited(UsageRateLimitedException(UsageFeature.CORRECTION, 10))
        assertMatches("rateLimited", response)
        assertEquals("10", response.headers.getFirst(HttpHeaders.RETRY_AFTER))

        val ocrResponse = ocrHandler.usageRateLimited(UsageRateLimitedException(UsageFeature.OCR, 3))
        assertEquals(429, ocrResponse.statusCode.value())
        assertEquals("3", ocrResponse.headers.getFirst(HttpHeaders.RETRY_AFTER))
        assertEquals("rate_limited", ocrResponse.body?.error?.code)
    }

    private fun assertMatches(
        fixtureName: String,
        response: ResponseEntity<*>,
    ) {
        val fixture = fixtures.get(fixtureName)
        assertEquals(fixture.get("status").intValue(), response.statusCode.value())
        val actualBody: JsonNode = objectMapper.valueToTree(response.body)
        assertEquals(fixture.get("body"), actualBody)
        if (fixture.get("retryAfter").booleanValue()) {
            assertEquals(true, response.headers.getFirst(HttpHeaders.RETRY_AFTER)?.toLongOrNull()?.let { it > 0 })
        } else {
            assertNull(response.headers.getFirst(HttpHeaders.RETRY_AFTER))
        }
    }
}
