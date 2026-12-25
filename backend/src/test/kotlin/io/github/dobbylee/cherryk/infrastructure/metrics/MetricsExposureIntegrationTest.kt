package io.github.dobbylee.cherryk.infrastructure.metrics

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.presentation.MutableGlobalLimitPolicy
import io.github.dobbylee.cherryk.presentation.UsageProtectionEndpointTestConfiguration
import io.micrometer.core.instrument.MeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@SpringBootTest(
    properties = [
        "cherryk.metrics.server.address=127.0.0.1",
        "cherryk.metrics.server.port=0",
        "cherryk.usage.daily-limits.correction=1",
        "cherryk.usage.rate-limits-per-minute.correction=2",
    ],
)
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(UsageProtectionEndpointTestConfiguration::class)
class MetricsExposureIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val identityResolver: OidcIdentityResolver,
    @Autowired private val meterRegistry: MeterRegistry,
    @Autowired private val metricsServer: PrometheusMetricsServer,
    @Autowired private val globalLimits: MutableGlobalLimitPolicy,
) : PostgreSqlIntegrationTest() {
    @BeforeEach
    fun reset() {
        globalLimits.reset()
    }

    @Test
    fun `counts each usage rejection reason once without exposing learner data`() {
        val subject = createUser()
        val before = scrape()
        // Registered before any rejection so the first one is visible to rate queries.
        REASONS.forEach { reason -> rejections(before, reason) }

        mockMvc.perform(correction(subject)).andExpect(status().isOk)
        mockMvc.perform(correction(subject)).andExpect(status().isTooManyRequests)
        mockMvc.perform(correction(subject)).andExpect(status().isTooManyRequests)
        globalLimits.limits[UsageFeature.CORRECTION] = 0
        mockMvc
            .perform(correction(createUser()))
            .andExpect(status().isServiceUnavailable)

        // Providers are fakes here, so record what an instrumented HTTP client would.
        meterRegistry.counter("http.client.requests", "client.name", "provider.invalid").increment()

        val after = scrape()
        REASONS.forEach { reason ->
            assertEquals(1.0, rejections(after, reason) - rejections(before, reason), reason)
        }
        assertContains(after, """uri="/api/v1/corrections"""")
        assertContains(after, "hikaricp_connections_pending")
        assertContains(after, "jvm_memory_used_bytes")
        // http_client_requests would label series with the configured provider host.
        listOf("http_client_requests", "spring_security_").forEach { name ->
            assertFalse(after.contains(name), name)
        }
        listOf(LEARNER_TEXT, subject, LEARNER_EMAIL).forEach { secret ->
            assertFalse(after.contains(secret), "metrics must not contain request or account data")
        }
    }

    @Test
    fun `application port exposes health but not metrics`() {
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk)
        listOf("/actuator/prometheus", "/actuator/metrics", "/metrics").forEach { path ->
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized)
            mockMvc.perform(get(path).with(user("metrics-reader"))).andExpect(status().isNotFound)
        }
    }

    private fun createUser(): String {
        val subject = "metrics-${UUID.randomUUID()}"
        identityResolver.resolveOrCreate(
            OidcIdentityProfile(
                issuer = GOOGLE_ISSUER,
                subject = subject,
                email = null,
                emailVerified = false,
                displayName = "Metrics learner",
                image = null,
            ),
        )
        return subject
    }

    private fun scrape(): String {
        val response =
            HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:${metricsServer.port}/metrics")).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, response.statusCode())
        return response.body()
    }

    private fun rejections(
        metrics: String,
        reason: String,
    ): Double {
        val series = """cherryk_usage_rejections_total{feature="correction",reason="$reason"} """
        return metrics.lineSequence().single { it.startsWith(series) }.removePrefix(series).toDouble()
    }

    private fun correction(subject: String) =
        post("/api/v1/corrections")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"text":"$LEARNER_TEXT","inputType":"text","level":"beginner","correctionStyle":"minimal"}""")
            .with(user(subject))
            .with(csrf())

    private fun user(subject: String) =
        oidcLogin().idToken { token ->
            token
                .issuer(GOOGLE_ISSUER)
                .subject(subject)
                .claim("email", LEARNER_EMAIL)
                .claim("email_verified", true)
        }
}

private const val LEARNER_TEXT = "저는 학교에 공부했어요."
private const val LEARNER_EMAIL = "metrics-learner@example.com"
private val REASONS = listOf("rate_limited", "daily_limit_reached", "usage_capacity_reached")
