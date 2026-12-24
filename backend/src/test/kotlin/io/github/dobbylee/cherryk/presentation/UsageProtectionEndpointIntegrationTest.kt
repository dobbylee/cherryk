package io.github.dobbylee.cherryk.presentation

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.ocr.OcrProviderException
import io.github.dobbylee.cherryk.application.usage.GlobalDailyUsageLimitPolicy
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.presentation.correction.ControllableCorrectionProvider
import io.github.dobbylee.cherryk.presentation.ocr.ControllableOcrProvider
import io.github.dobbylee.cherryk.presentation.ocr.OCR_IMAGE_FIELD_NAME
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlin.test.assertEquals

@SpringBootTest(
    properties = [
        "cherryk.usage.daily-limits.correction=10",
        "cherryk.usage.daily-limits.ocr=10",
        "cherryk.usage.rate-limits-per-minute.correction=1",
        "cherryk.usage.rate-limits-per-minute.ocr=1",
    ],
)
@AutoConfigureMockMvc
@Import(UsageProtectionEndpointTestConfiguration::class)
class UsageProtectionEndpointIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val identityResolver: OidcIdentityResolver,
    @Autowired private val correctionProvider: ControllableCorrectionProvider,
    @Autowired private val ocrProvider: ControllableOcrProvider,
    @Autowired private val globalLimits: MutableGlobalLimitPolicy,
    @Autowired private val jdbcClient: JdbcClient,
) : PostgreSqlIntegrationTest() {
    @BeforeEach
    fun reset() {
        correctionProvider.reset()
        ocrProvider.reset()
        globalLimits.reset()
        jdbcClient
            .sql("DELETE FROM global_usage_counters WHERE usage_date = '$PROTECTION_DATE'")
            .update()
    }

    @Test
    fun `correction global capacity returns 503 with Retry-After before the provider call`() {
        val user = createUser()
        globalLimits.limits[UsageFeature.CORRECTION] = 0

        mockMvc
            .perform(correctionRequest(user.subject))
            .andExpect(status().isServiceUnavailable)
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, SECONDS_UNTIL_NEXT_UTC_DAY))
            .andExpect(jsonPath("$.error.code").value("usage_capacity_reached"))
            .andExpect(
                jsonPath("$.error.message")
                    .value("CherryK has reached today's correction capacity. Please try again later."),
            )

        assertEquals(0, correctionProvider.callCount)
        assertEquals(0, reservationCount(user.id))
        assertEquals(0, userUnits(user.id, UsageFeature.CORRECTION))
    }

    @Test
    fun `ocr global capacity returns 503 once the shared budget is spent`() {
        val first = createUser()
        val second = createUser()
        globalLimits.limits[UsageFeature.OCR] = 1

        mockMvc.perform(ocrRequest(first.subject)).andExpect(status().isOk)
        mockMvc
            .perform(ocrRequest(second.subject))
            .andExpect(status().isServiceUnavailable)
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, SECONDS_UNTIL_NEXT_UTC_DAY))
            .andExpect(jsonPath("$.error.code").value("usage_capacity_reached"))
            .andExpect(
                jsonPath("$.error.message")
                    .value("CherryK has reached today's photo upload capacity. Please try again later."),
            )

        assertEquals(1, ocrProvider.callCount)
        assertEquals(1, globalUnits(UsageFeature.OCR))
        assertEquals(0, userUnits(second.id, UsageFeature.OCR))
    }

    @Test
    fun `correction rate limit returns 429 with Retry-After and creates no reservation`() {
        val user = createUser()

        mockMvc.perform(correctionRequest(user.subject)).andExpect(status().isOk)
        mockMvc
            .perform(correctionRequest(user.subject))
            .andExpect(status().isTooManyRequests)
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
            .andExpect(jsonPath("$.error.code").value("rate_limited"))
            .andExpect(
                jsonPath("$.error.message")
                    .value("Too many correction requests. Please wait a moment and try again."),
            )

        assertEquals(1, correctionProvider.callCount)
        assertEquals(1, reservationCount(user.id))
        assertEquals(1, userUnits(user.id, UsageFeature.CORRECTION))
        assertEquals(1, globalUnits(UsageFeature.CORRECTION))
    }

    @Test
    fun `ocr rate limit returns 429 with Retry-After and creates no reservation`() {
        val user = createUser()

        mockMvc.perform(ocrRequest(user.subject)).andExpect(status().isOk)
        mockMvc
            .perform(ocrRequest(user.subject))
            .andExpect(status().isTooManyRequests)
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
            .andExpect(jsonPath("$.error.code").value("rate_limited"))
            .andExpect(
                jsonPath("$.error.message")
                    .value("Too many photo uploads. Please wait a moment and try again."),
            )

        assertEquals(1, ocrProvider.callCount)
        assertEquals(1, reservationCount(user.id))
        assertEquals(1, userUnits(user.id, UsageFeature.OCR))
    }

    @Test
    fun `provider failures release both the user and global counters`() {
        val user = createUser()
        correctionProvider.failure =
            CorrectionProviderException(code = "timeout", message = "Secret detail.", retryable = true)
        ocrProvider.failure = OcrProviderException(code = "timeout", message = "Secret detail.")

        mockMvc.perform(correctionRequest(user.subject)).andExpect(status().isInternalServerError)
        mockMvc.perform(ocrRequest(user.subject)).andExpect(status().isInternalServerError)

        assertEquals(0, userUnits(user.id, UsageFeature.CORRECTION))
        assertEquals(0, userUnits(user.id, UsageFeature.OCR))
        assertEquals(0, globalUnits(UsageFeature.CORRECTION))
        assertEquals(0, globalUnits(UsageFeature.OCR))
        assertEquals(2, reservationCount(user.id, status = "released"))
    }

    private fun createUser(): TestUser {
        val subject = "usage-protection-${UUID.randomUUID()}"
        val user =
            identityResolver.resolveOrCreate(
                OidcIdentityProfile(
                    issuer = GOOGLE_ISSUER,
                    subject = subject,
                    email = null,
                    emailVerified = false,
                    displayName = "Usage protection learner",
                    image = null,
                ),
            )
        return TestUser(id = user.id, subject = subject)
    }

    private fun correctionRequest(subject: String) =
        post("/api/v1/corrections")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """{"text":"저는 학교에 공부했어요.","inputType":"text","level":"beginner","correctionStyle":"minimal"}""",
            ).with(oidcUser(subject))
            .with(csrf())

    private fun ocrRequest(subject: String) =
        multipart("/api/v1/ocr/extract")
            .file(MockMultipartFile(OCR_IMAGE_FIELD_NAME, "writing.jpg", MediaType.IMAGE_JPEG_VALUE, jpeg()))
            .with(oidcUser(subject))
            .with(csrf())

    private fun oidcUser(subject: String) =
        oidcLogin().idToken { token ->
            token
                .issuer(GOOGLE_ISSUER)
                .subject(subject)
                .claim("email", "learner@example.com")
                .claim("email_verified", true)
        }

    private fun userUnits(
        userId: Long,
        feature: UsageFeature,
    ): Long =
        jdbcClient
            .sql(
                """
                SELECT coalesce(sum(units), 0)
                FROM usage_counters
                WHERE user_id = :userId AND usage_date = '$PROTECTION_DATE' AND feature = :feature
                """.trimIndent(),
            ).param("userId", userId)
            .param("feature", feature.databaseValue)
            .query(Long::class.java)
            .single()

    private fun globalUnits(feature: UsageFeature): Long =
        jdbcClient
            .sql(
                """
                SELECT coalesce(sum(units), 0)
                FROM global_usage_counters
                WHERE usage_date = '$PROTECTION_DATE' AND feature = :feature
                """.trimIndent(),
            ).param("feature", feature.databaseValue)
            .query(Long::class.java)
            .single()

    private fun reservationCount(
        userId: Long,
        status: String? = null,
    ): Int =
        jdbcClient
            .sql(
                """
                SELECT count(*)::int
                FROM usage_reservations
                WHERE user_id = :userId
                  AND (CAST(:status AS text) IS NULL OR status = :status)
                """.trimIndent(),
            ).param("userId", userId)
            .param("status", status)
            .query(Int::class.java)
            .single()

    private fun jpeg(): ByteArray {
        val output = ByteArrayOutputStream()
        check(ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", output))
        return output.toByteArray()
    }
}

private data class TestUser(
    val id: Long,
    val subject: String,
)

class MutableGlobalLimitPolicy : GlobalDailyUsageLimitPolicy {
    val limits = ConcurrentHashMap<UsageFeature, Long>()

    override fun limitFor(feature: UsageFeature): Long = limits[feature] ?: DEFAULT_TEST_GLOBAL_LIMIT

    fun reset() {
        limits.clear()
    }
}

@TestConfiguration(proxyBeanMethods = false)
class UsageProtectionEndpointTestConfiguration {
    @Bean
    @Primary
    fun usageProtectionCorrectionProvider() = ControllableCorrectionProvider()

    @Bean
    @Primary
    fun usageProtectionOcrProvider() = ControllableOcrProvider()

    @Bean
    @Primary
    fun mutableGlobalLimitPolicy() = MutableGlobalLimitPolicy()

    @Bean
    @Primary
    fun usageProtectionClock(): Clock = Clock.fixed(Instant.parse("${PROTECTION_DATE}T23:59:30Z"), ZoneOffset.UTC)
}

private const val PROTECTION_DATE = "2031-03-15"
private const val SECONDS_UNTIL_NEXT_UTC_DAY = "30"
private const val DEFAULT_TEST_GLOBAL_LIMIT = 1000L
