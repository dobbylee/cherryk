package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.platform.web.AuthCookies
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames
import java.time.Clock
import java.time.Duration

/**
 * Keeps the pending Google login in a signed cookie instead of a server session.
 *
 * The cookie is signed but not encrypted: its owner can read the nonce and the PKCE
 * verifier. Clearing it stops the same browser from repeating a callback. A kept copy
 * stays valid until it expires, and then only the provider's single-use code stops it.
 */
class SignedCookieAuthorizationRequestRepository(
    private val clientRegistrations: ClientRegistrationRepository,
    authKeys: AuthKeys,
    private val authCookies: AuthCookies,
    clock: Clock,
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private val jwts =
        PurposeJwts(
            authKeys = authKeys,
            purpose = AuthKeyPurpose.OAUTH_STATE,
            type = "cherryk-oauth+jwt",
            issuer = "https://cherryk.kr/oauth",
            audience = "cherryk-oauth",
            clock = clock,
        )

    override fun loadAuthorizationRequest(request: HttpServletRequest): OAuth2AuthorizationRequest? =
        readCookie(request)?.takeIf { it.isAnsweredBy(request) }

    override fun saveAuthorizationRequest(
        authorizationRequest: OAuth2AuthorizationRequest,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        // Spring skips the nonce and PKCE checks when these are absent, so never start without them.
        val claims =
            mapOf(
                REGISTRATION_ID to authorizationRequest.getAttribute<String>(OAuth2ParameterNames.REGISTRATION_ID),
                STATE to authorizationRequest.state,
                NONCE to authorizationRequest.getAttribute<String>(OidcParameterNames.NONCE),
                CODE_VERIFIER to authorizationRequest.getAttribute<String>(PkceParameterNames.CODE_VERIFIER),
                REDIRECT_URI to authorizationRequest.redirectUri,
            ).mapValues { (name, value) -> checkNotNull(value) { "The authorization request has no $name." } }

        val value = jwts.encode(LIFETIME) { claims.forEach { (name, claim) -> claim(name, claim) } }
        check(value.length <= MAX_VALUE_LENGTH) { "The authorization request does not fit in a cookie." }
        response.addCookie(authCookies.oauthRequest(value, LIFETIME))
    }

    override fun removeAuthorizationRequest(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): OAuth2AuthorizationRequest? {
        val pending = readCookie(request)
        if (pending != null && !pending.isAnsweredBy(request)) {
            // An older tab came back. The newer login that replaced it can still finish.
            return null
        }
        // There is nothing to clear when the browser sent no cookie.
        if (request.oauthCookies().isNotEmpty()) {
            response.addCookie(authCookies.clearedOAuthRequest())
        }
        return pending
    }

    private fun readCookie(request: HttpServletRequest): OAuth2AuthorizationRequest? {
        // The browser never holds two of these unless something else planted one.
        val value =
            request
                .oauthCookies()
                .singleOrNull()
                ?.value
                ?.takeIf { it.length <= MAX_VALUE_LENGTH }
                ?: return null
        val jwt = jwts.decode(value) ?: return null
        val registrationId = jwt.getClaimAsString(REGISTRATION_ID) ?: return null
        val state = jwt.getClaimAsString(STATE) ?: return null
        val nonce = jwt.getClaimAsString(NONCE) ?: return null
        val codeVerifier = jwt.getClaimAsString(CODE_VERIFIER) ?: return null
        val redirectUri = jwt.getClaimAsString(REDIRECT_URI) ?: return null
        val registration = clientRegistrations.findByRegistrationId(registrationId) ?: return null
        val authorizationUri = registration.providerDetails.authorizationUri ?: return null

        return OAuth2AuthorizationRequest
            .authorizationCode()
            .authorizationUri(authorizationUri)
            .clientId(registration.clientId)
            .scopes(registration.scopes)
            .redirectUri(redirectUri)
            .state(state)
            .attributes(
                mapOf(
                    OAuth2ParameterNames.REGISTRATION_ID to registrationId,
                    OidcParameterNames.NONCE to nonce,
                    PkceParameterNames.CODE_VERIFIER to codeVerifier,
                ),
            ).build()
    }

    private fun OAuth2AuthorizationRequest.isAnsweredBy(request: HttpServletRequest) =
        state == request.getParameter(OAuth2ParameterNames.STATE)

    private fun HttpServletRequest.oauthCookies() = cookies.orEmpty().filter { it.name == AuthCookies.OAUTH_REQUEST }

    private fun HttpServletResponse.addCookie(cookie: ResponseCookie) =
        addHeader(HttpHeaders.SET_COOKIE, cookie.toString())

    private companion object {
        const val REGISTRATION_ID = "reg"
        const val STATE = "state"
        const val NONCE = "nonce"
        const val CODE_VERIFIER = "code_verifier"
        const val REDIRECT_URI = "redirect_uri"
        val LIFETIME: Duration = Duration.ofMinutes(10)

        // Browsers silently drop a cookie over 4096 bytes including its name and attributes.
        const val MAX_VALUE_LENGTH = 3_840
    }
}
