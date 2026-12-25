package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import io.github.dobbylee.cherryk.infrastructure.metrics.SignInOutcome
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.web.DefaultRedirectStrategy
import org.springframework.security.web.authentication.AuthenticationFailureHandler

/**
 * Sends every failed login to the same page. Spring's own handler stores the exception
 * in an existing session even when it is told not to create one.
 *
 * The response is a redirect, so error tracking never sees these failures. The metric
 * and the log line are the only signs that logins are broken.
 */
class SessionlessLoginFailureHandler(
    private val metrics: AuthMetrics,
) : AuthenticationFailureHandler {
    private val redirectStrategy = DefaultRedirectStrategy()

    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        exception: AuthenticationException,
    ) {
        if (exception.isRejection()) {
            metrics.record(SignInOutcome.REJECTED)
        } else {
            metrics.record(SignInOutcome.FAILED)
            // Types only: messages can quote an email address or a provider response.
            val types = generateSequence<Throwable>(exception) { it.cause }.take(MAX_LOGGED_CAUSES)
            logger.warn("A login failed ({}).", types.joinToString(" < ") { it.javaClass.simpleName })
        }
        redirectStrategy.sendRedirect(request, response, "/?authError=login_failed")
    }

    /** Anything that is not a known answer to the learner's own login counts as our failure. */
    private fun AuthenticationException.isRejection(): Boolean =
        this is BadCredentialsException ||
            (this is OAuth2AuthenticationException && error.errorCode in REJECTIONS)

    private companion object {
        val logger = LoggerFactory.getLogger(SessionlessLoginFailureHandler::class.java)
        const val MAX_LOGGED_CAUSES = 5
        val REJECTIONS =
            setOf(
                OAuth2ErrorCodes.ACCESS_DENIED,
                OAuth2ErrorCodes.INVALID_REQUEST,
                OAuth2ErrorCodes.INVALID_GRANT,
                "authorization_request_not_found",
                "invalid_state_parameter",
                "invalid_nonce",
                "identity_link_required",
            )
    }
}
