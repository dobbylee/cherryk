package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionlessLoginFailureHandlerTest {
    @Test
    fun `a failed login redirects without creating a session or writing to an existing one`() {
        val existing = MockHttpSession()

        listOf(null, existing).forEach { session ->
            val request = MockHttpServletRequest().apply { session?.let(::setSession) }
            val response = MockHttpServletResponse()
            SessionlessLoginFailureHandler(AuthMetrics(SimpleMeterRegistry()))
                .onAuthenticationFailure(request, response, BadCredentialsException("learner@example.com"))

            assertEquals("/?authError=login_failed", response.redirectedUrl)
            if (session == null) assertNull(request.getSession(false))
        }
        assertEquals(emptyList(), existing.attributeNames.toList())
    }

    @Test
    fun `only known answers to a login count as rejected`() {
        val registry = SimpleMeterRegistry()
        val handler = SessionlessLoginFailureHandler(AuthMetrics(registry))
        val rejected =
            listOf("access_denied", "authorization_request_not_found", "invalid_state_parameter", "invalid_nonce", "identity_link_required", "invalid_grant")
        val failed = listOf("invalid_token_response", "invalid_client", "invalid_id_token", "server_error")

        (rejected + failed).forEach {
            handler.onAuthenticationFailure(MockHttpServletRequest(), MockHttpServletResponse(), OAuth2AuthenticationException(it))
        }

        val count = { outcome: String -> registry.get("cherryk.auth.sign_in").tag("outcome", outcome).counter().count() }
        assertEquals(rejected.size.toDouble(), count("rejected"))
        assertEquals(failed.size.toDouble(), count("failed"))
    }
}
