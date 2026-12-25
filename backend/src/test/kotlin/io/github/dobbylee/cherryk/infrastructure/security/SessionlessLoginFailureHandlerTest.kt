package io.github.dobbylee.cherryk.infrastructure.security

import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.BadCredentialsException
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionlessLoginFailureHandlerTest {
    @Test
    fun `a failed login redirects without creating a session or writing to an existing one`() {
        val existing = MockHttpSession()

        listOf(null, existing).forEach { session ->
            val request = MockHttpServletRequest().apply { session?.let(::setSession) }
            val response = MockHttpServletResponse()
            SessionlessLoginFailureHandler()
                .onAuthenticationFailure(request, response, BadCredentialsException("learner@example.com"))

            assertEquals("/?authError=login_failed", response.redirectedUrl)
            if (session == null) assertNull(request.getSession(false))
        }
        assertEquals(emptyList(), existing.attributeNames.toList())
    }
}
