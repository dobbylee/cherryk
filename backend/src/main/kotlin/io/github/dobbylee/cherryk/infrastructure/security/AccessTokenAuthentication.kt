package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipals
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import jakarta.servlet.http.HttpServletRequest
import org.springframework.dao.DataAccessException
import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.AuthenticationServiceException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver
import org.springframework.security.web.authentication.AuthenticationConverter
import org.springframework.security.web.csrf.CsrfFilter
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import java.time.Clock

// Accepts only the Authorization header. A header that starts with "bearer" but is malformed throws.
private val bearerTokens = DefaultBearerTokenResolver()

/**
 * Picks the one credential of a request. A Bearer header is used alone, even when it
 * is unusable. The access cookie does not apply below `/api/auth`, where an expired
 * one must not block refreshing, signing out, or signing in again.
 */
class RequestAccessTokenConverter : AuthenticationConverter {
    override fun convert(request: HttpServletRequest): Authentication? =
        (bearerTokens.resolve(request) ?: accessCookie(request))?.let(::PresentedAccessToken)

    private fun accessCookie(request: HttpServletRequest): String? =
        if (AUTH_PATHS.matches(request)) null else AuthCookies.accessToken(request)

    private companion object {
        val AUTH_PATHS: RequestMatcher = PathPatternRequestMatcher.withDefaults().matcher("/api/auth/**")
    }
}

/**
 * Every unsafe request needs a CSRF token unless a well-formed Bearer header is its
 * only credential. A browser can be made to send cookies but not that header.
 */
class CookieCsrfProtectionMatcher : RequestMatcher {
    override fun matches(request: HttpServletRequest): Boolean =
        CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request) &&
            (AuthCookies.isPresent(request) || !hasWellFormedBearer(request))

    private fun hasWellFormedBearer(request: HttpServletRequest): Boolean =
        try {
            bearerTokens.resolve(request) != null
        } catch (_: OAuth2AuthenticationException) {
            false
        }
}

/**
 * Accepts an access token only while its device session and user exist in the
 * database, so signing out or deleting the account applies to the next request.
 */
class AccessTokenAuthenticationManager(
    private val verifier: AccessTokenVerifier,
    private val principals: SignedInPrincipals,
    private val clock: Clock,
) : AuthenticationManager {
    override fun authenticate(authentication: Authentication): Authentication {
        val token =
            verifier.verify((authentication as PresentedAccessToken).credentials)
                ?: throw BadCredentialsException("The access token is not valid.")
        val principal =
            try {
                principals.find(token, clock.instant())
            } catch (exception: DataAccessException) {
                throw AuthenticationServiceException("The device session could not be checked.", exception)
            }
        if (principal == null) {
            throw BadCredentialsException("The device session has ended.")
        }
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, emptyList())
    }
}

/** Carries the token as credentials, which [toString] never prints. */
private class PresentedAccessToken(
    private val token: String,
) : AbstractAuthenticationToken(emptyList()) {
    override fun getCredentials(): String = token

    override fun getPrincipal(): String = "access token"
}
