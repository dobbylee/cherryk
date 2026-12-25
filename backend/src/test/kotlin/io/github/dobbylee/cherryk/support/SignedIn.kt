package io.github.dobbylee.cherryk.support

import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import io.github.dobbylee.cherryk.application.auth.LoginMethod
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import jakarta.servlet.http.Cookie
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.web.servlet.request.RequestPostProcessor

/**
 * Signs a request in without a token or a device session, and the user row is not checked.
 * Admin routes still read the role of [userId] from the database. The extra cookie makes the
 * request look like one from a signed-in browser, which decides how a CSRF failure is answered.
 */
fun signedIn(
    userId: Long,
    displayName: String? = "Test learner",
    level: UserLevel = UserLevel.BEGINNER,
    ageConfirmed: Boolean = true,
): RequestPostProcessor {
    val principal =
        SignedInPrincipal(
            applicationUser = AuthenticatedUser(userId, displayName, level),
            sessionId = 1,
            loginMethod = LoginMethod.GOOGLE,
            timeZone = null,
            ageConfirmed = ageConfirmed,
        )
    val login = authentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, emptyList()))
    return RequestPostProcessor { request ->
        login.postProcessRequest(request.withCookie(AuthCookies.REFRESH_TOKEN, "test"))
    }
}

/**
 * Repeats the CSRF cookie in a header like the web client. Spring's own test support
 * would replace the application's token repository with one that needs servlet sessions.
 */
fun csrf() =
    RequestPostProcessor { request ->
        request.withCookie("XSRF-TOKEN", "test-csrf-token").apply { addHeader("X-XSRF-TOKEN", "test-csrf-token") }
    }

private fun MockHttpServletRequest.withCookie(
    name: String,
    value: String,
) = apply { setCookies(*cookies.orEmpty(), Cookie(name, value)) }

fun JdbcClient.grantAdmin(userId: Long) {
    sql("INSERT INTO user_roles (user_id, role, granted_by, granted_at) VALUES (:userId, 'admin', 'operator', now())")
        .param("userId", userId)
        .update()
}
