package io.github.dobbylee.cherryk.infrastructure.errortracking

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.correction.CorrectionOutputException
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.ocr.OcrProviderException
import io.github.dobbylee.cherryk.application.quiz.QuizDraftProvider
import io.github.dobbylee.cherryk.application.quiz.QuizDraftProviderException
import io.github.dobbylee.cherryk.application.quiz.QuizReadRepository
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.learning.application.LearningActivityHistory
import io.github.dobbylee.cherryk.presentation.MutableGlobalLimitPolicy
import io.github.dobbylee.cherryk.presentation.UsageProtectionEndpointTestConfiguration
import io.github.dobbylee.cherryk.presentation.correction.ControllableCorrectionProvider
import io.github.dobbylee.cherryk.presentation.ocr.ControllableOcrProvider
import io.github.dobbylee.cherryk.presentation.ocr.OCR_IMAGE_FIELD_NAME
import io.github.dobbylee.cherryk.support.SentryCollector
import io.github.dobbylee.cherryk.support.SentryEnvelopeText
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Exercises the real controllers and handlers that turn exceptions into responses. */
@SpringBootTest(
    properties = [
        "cherryk.security.admin-emails=$EMAIL",
        "cherryk.usage.daily-limits.correction=1",
        "cherryk.usage.rate-limits-per-minute.correction=2",
    ],
)
@AutoConfigureMockMvc
@Import(UsageProtectionEndpointTestConfiguration::class, FailingAdaptersConfiguration::class)
class ServerErrorReportingIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val identityResolver: OidcIdentityResolver,
    @Autowired private val correctionProvider: ControllableCorrectionProvider,
    @Autowired private val ocrProvider: ControllableOcrProvider,
    @Autowired private val globalLimits: MutableGlobalLimitPolicy,
    @Autowired private val errorTracking: SentryErrorTracking,
) : PostgreSqlIntegrationTest() {
    @BeforeEach
    fun reset() {
        correctionProvider.reset()
        ocrProvider.reset()
        globalLimits.reset()
        restoreEventBudget()
    }

    @Test
    fun `reports each failure a handler turned into a 5xx once with its original cause`() {
        correctionProvider.failure = CorrectionProviderException("timeout", TEXT)
        assertReported(
            correction(createUser()),
            500,
            "/api/v1/corrections",
            "timeout",
            listOf("CorrectionProviderException", "CorrectionUnavailableException"),
        )

        correctionProvider.failure = CorrectionOutputException()
        assertReported(
            correction(createUser()),
            502,
            "/api/v1/corrections",
            "invalid_ai_output",
            listOf("CorrectionOutputException"),
        )

        globalLimits.limits[UsageFeature.CORRECTION] = 0
        assertReported(
            correction(createUser()),
            503,
            "/api/v1/corrections",
            "usage_capacity_reached",
            listOf("UsageCapacityReachedException"),
        )

        ocrProvider.failure = OcrProviderException("request_failed", TEXT)
        assertReported(
            ocr(createUser()),
            500,
            "/api/v1/ocr/extract",
            "request_failed",
            listOf("OcrProviderException", "OcrUnavailableException"),
        )

        assertReported(
            get("/api/v1/quizzes/recommend").param("tags", "word_choice").with(user(createUser())),
            500,
            "/api/v1/quizzes/recommend",
            null,
            listOf("IllegalStateException", "QuizUnavailableException"),
        )

        assertReported(
            generateDrafts(createUser()),
            502,
            "/api/v1/admin/quizzes/generate-drafts",
            "invalid_ai_output",
            listOf("QuizDraftProviderException", "AdminQuizApplicationException"),
        )

        assertReported(
            get("/api/v1/learning/rhythm").param("timeZone", "Asia/Seoul").with(user(createUser())),
            500,
            "/api/v1/learning/rhythm",
            null,
            listOf("IllegalStateException"),
        )
    }

    @Test
    fun `sends nothing for successful and rejected requests`() {
        val subject = createUser()
        mockMvc.perform(correction(subject)).andExpect(status().isOk)
        repeat(2) { mockMvc.perform(correction(subject)).andExpect(status().isTooManyRequests) }
        mockMvc.perform(get("/api/v1/learning/rhythm")).andExpect(status().isUnauthorized)
        mockMvc
            .perform(post("/api/v1/corrections").content(TEXT).with(user(subject)).with(csrf()))
            .andExpect(status().isBadRequest)
        mockMvc
            .perform(patch("/api/v1/admin/quizzes/987654321").contentType(MediaType.APPLICATION_JSON).content("{}").with(user(subject)))
            .andExpect(status().isForbidden)
        mockMvc
            .perform(
                patch("/api/v1/admin/quizzes/987654321")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"status":"approved"}""")
                    .with(user(subject))
                    .with(csrf()),
            ).andExpect(status().isNotFound)
        mockMvc.perform(get("/missing").with(user(subject))).andExpect(status().isNotFound)

        assertEquals(emptyList(), collector.drain())
    }

    private fun assertReported(
        request: AbstractMockHttpServletRequestBuilder<*>,
        status: Int,
        route: String,
        errorCode: String?,
        exceptionTypes: List<String>,
    ) {
        restoreEventBudget()
        mockMvc.perform(request).andExpect(status().`is`(status))

        val envelope: SentryEnvelopeText = collector.drain().single()
        assertEquals(route, envelope.event["transaction"].stringValue())
        assertEquals(status.toString(), envelope.tag("http.status_code"))
        assertEquals(errorCode, envelope.tag("error.code"))
        assertEquals(exceptionTypes, envelope.exceptionTypes)
        listOf(TEXT, EMAIL, SUBJECT_PREFIX).forEach { assertFalse(envelope.raw.contains(it), it) }
    }

    /** The clock is fixed here, so only a restart opens a new budget window. */
    private fun restoreEventBudget() {
        errorTracking.stop()
        errorTracking.start()
    }

    private fun createUser(): String {
        val subject = "$SUBJECT_PREFIX${UUID.randomUUID()}"
        identityResolver.resolveOrCreate(
            OidcIdentityProfile(
                issuer = GOOGLE_ISSUER,
                subject = subject,
                email = null,
                emailVerified = false,
                displayName = "Learner",
                image = null,
            ),
        )
        return subject
    }

    private fun correction(subject: String) =
        post("/api/v1/corrections")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"text":"$TEXT","inputType":"text","level":"beginner","correctionStyle":"minimal"}""")
            .with(user(subject))
            .with(csrf())

    private fun ocr(subject: String) =
        multipart("/api/v1/ocr/extract")
            .file(MockMultipartFile(OCR_IMAGE_FIELD_NAME, "writing.jpg", MediaType.IMAGE_JPEG_VALUE, jpeg()))
            .with(user(subject))
            .with(csrf())

    private fun generateDrafts(subject: String) =
        post("/api/v1/admin/quizzes/generate-drafts")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"tag":"particle_object","difficulty":"beginner","count":1,"instruction":"$TEXT"}""")
            .with(user(subject))
            .with(csrf())

    private fun user(subject: String) =
        oidcLogin().idToken { token ->
            token
                .issuer(GOOGLE_ISSUER)
                .subject(subject)
                .claim("email", EMAIL)
                .claim("email_verified", true)
        }

    private fun jpeg(): ByteArray {
        val output = ByteArrayOutputStream()
        check(ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", output))
        return output.toByteArray()
    }

    companion object {
        private val collector = SentryCollector()

        @DynamicPropertySource
        @JvmStatic
        fun errorTrackingProperties(registry: DynamicPropertyRegistry) {
            registry.add("cherryk.error-tracking.dsn", collector::dsn)
        }
    }
}

@TestConfiguration(proxyBeanMethods = false)
class FailingAdaptersConfiguration {
    @Bean
    @Primary
    fun failingQuizReadRepository() = failing<QuizReadRepository>()

    @Bean
    @Primary
    fun failingLearningActivityHistory() = failing<LearningActivityHistory>()

    @Bean
    @Primary
    fun failingQuizDraftProvider() = QuizDraftProvider { throw QuizDraftProviderException("invalid_response", TEXT) }

    private inline fun <reified T : Any> failing(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, arguments ->
            when (method.name) {
                "equals" -> proxy === arguments.single()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "failing ${T::class.simpleName}"
                else -> throw IllegalStateException(TEXT)
            }
        } as T
}

private const val TEXT = "저는 학교에 공부했어요"
private const val EMAIL = "error-tracking@example.com"
private const val SUBJECT_PREFIX = "error-tracking-subject-"
