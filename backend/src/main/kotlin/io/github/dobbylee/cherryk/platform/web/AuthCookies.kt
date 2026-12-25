package io.github.dobbylee.cherryk.platform.web

import org.springframework.http.ResponseCookie
import java.time.Duration

/**
 * The only place that creates and clears authentication cookies. A browser drops a
 * cookie only when it is cleared with the path it was created with.
 */
class AuthCookies(
    private val secure: Boolean,
) {
    fun oauthRequest(
        value: String,
        maxAge: Duration,
    ) = cookie(OAUTH_REQUEST, value, OAUTH_REQUEST_PATH, maxAge)

    fun clearedOAuthRequest() = cookie(OAUTH_REQUEST, "", OAUTH_REQUEST_PATH, Duration.ZERO)

    private fun cookie(
        name: String,
        value: String,
        path: String,
        maxAge: Duration,
    ): ResponseCookie =
        ResponseCookie
            .from(name, value)
            .path(path)
            .maxAge(maxAge)
            .httpOnly(true)
            .secure(secure)
            .sameSite("Lax")
            .build()

    companion object {
        const val OAUTH_REQUEST = "CHERRYK_OAUTH"
        private const val OAUTH_REQUEST_PATH = "/api/auth/callback"
    }
}
