package io.github.dobbylee.cherryk.infrastructure.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.DefaultRedirectStrategy
import org.springframework.security.web.authentication.AuthenticationFailureHandler

/**
 * Sends every failed login to the same page. Spring's own handler stores the exception
 * in an existing session even when it is told not to create one.
 */
class SessionlessLoginFailureHandler : AuthenticationFailureHandler {
    private val redirectStrategy = DefaultRedirectStrategy()

    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        exception: AuthenticationException,
    ) = redirectStrategy.sendRedirect(request, response, "/?authError=login_failed")
}
