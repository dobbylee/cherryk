package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpMethod
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Until the learner confirms their age, only the listed requests are allowed. New
 * endpoints are therefore blocked by default.
 */
class AgeConfirmationFilter(
    private val errors: SecurityErrorResponses,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? SignedInPrincipal
        if (principal == null || principal.ageConfirmed || ALLOWED.any { it.matches(request) }) {
            filterChain.doFilter(request, response)
        } else {
            errors.onboardingRequired(response)
        }
    }

    private companion object {
        val ALLOWED: List<RequestMatcher> =
            with(PathPatternRequestMatcher.withDefaults()) {
                listOf(
                    matcher("/api/auth/**"),
                    matcher(HttpMethod.GET, "/api/v1/auth/me"),
                    matcher(HttpMethod.POST, "/api/v1/account/onboarding"),
                    matcher(HttpMethod.POST, "/api/v1/account/export"),
                    matcher(HttpMethod.POST, "/api/v1/account/deletion"),
                )
            }
    }
}

/** Must run directly around the authorization filter, whose role check can fail with the database. */
class AdminRoleFailureFilter(
    private val errors: SecurityErrorResponses,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        try {
            filterChain.doFilter(request, response)
        } catch (exception: AdminRoleUnavailableException) {
            errors.unavailable(request, response, exception)
        }
    }
}
