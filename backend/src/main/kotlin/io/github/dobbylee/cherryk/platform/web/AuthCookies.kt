package io.github.dobbylee.cherryk.platform.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.web.util.WebUtils
import java.time.Duration

/**
 * The only place that reads, creates, and clears authentication cookies. A browser
 * drops a cookie only when it is cleared with the path it was created with.
 */
class AuthCookies(
    private val secure: Boolean,
) {
    /**
     * Both cookies last as long as the device session. The access cookie outlives its
     * token on purpose: an expired token means "refresh", no cookie means "signed out".
     */
    fun addSignedIn(
        response: HttpServletResponse,
        accessToken: String,
        refreshToken: String,
    ) {
        response.add(cookie(ACCESS_TOKEN, accessToken, ACCESS_TOKEN_PATH, SESSION_LIFETIME))
        response.add(cookie(REFRESH_TOKEN, refreshToken, REFRESH_TOKEN_PATH, SESSION_LIFETIME))
    }

    fun clearSignedIn(response: HttpServletResponse) {
        response.add(cookie(ACCESS_TOKEN, "", ACCESS_TOKEN_PATH, Duration.ZERO))
        response.add(cookie(REFRESH_TOKEN, "", REFRESH_TOKEN_PATH, Duration.ZERO))
    }

    fun oauthRequest(
        value: String,
        maxAge: Duration,
    ) = cookie(OAUTH_REQUEST, value, OAUTH_REQUEST_PATH, maxAge)

    fun clearedOAuthRequest() = cookie(OAUTH_REQUEST, "", OAUTH_REQUEST_PATH, Duration.ZERO)

    private fun HttpServletResponse.add(cookie: ResponseCookie) = addHeader(HttpHeaders.SET_COOKIE, cookie.toString())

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
        const val ACCESS_TOKEN = "CHERRYK_ACCESS"
        const val REFRESH_TOKEN = "CHERRYK_REFRESH"
        const val OAUTH_REQUEST = "CHERRYK_OAUTH"
        private const val ACCESS_TOKEN_PATH = "/"
        private const val REFRESH_TOKEN_PATH = "/api/auth"
        private const val OAUTH_REQUEST_PATH = "/api/auth/callback"
        private val NAMES = setOf(ACCESS_TOKEN, REFRESH_TOKEN, OAUTH_REQUEST)

        // The same 90 days as the expiry of a device session.
        private val SESSION_LIFETIME: Duration = Duration.ofDays(90)

        fun accessToken(request: HttpServletRequest): String? = value(request, ACCESS_TOKEN)

        fun refreshToken(request: HttpServletRequest): String? = value(request, REFRESH_TOKEN)

        /** True for any authentication cookie, whether or not its value is usable. */
        fun isPresent(request: HttpServletRequest): Boolean = request.cookies.orEmpty().any { it.name in NAMES }

        private fun value(
            request: HttpServletRequest,
            name: String,
        ): String? = WebUtils.getCookie(request, name)?.value?.takeIf(String::isNotBlank)
    }
}
