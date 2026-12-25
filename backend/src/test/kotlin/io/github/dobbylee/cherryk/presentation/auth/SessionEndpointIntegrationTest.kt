package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.DeviceName
import io.github.dobbylee.cherryk.application.auth.RefreshResult
import io.github.dobbylee.cherryk.application.auth.RefreshToken
import io.github.dobbylee.cherryk.support.LostCommit
import io.github.dobbylee.cherryk.support.Reply
import io.github.dobbylee.cherryk.support.SignedInDevice
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import java.time.Duration
import java.util.Base64
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionEndpointIntegrationTest(
    @Autowired private val servletSessions: SessionRepository<*>,
) : TokenAuthIntegrationTest() {
    @Test
    fun `a refresh rotates both cookies and a prompt repeat returns the same refresh token`() {
        val device = signIn()
        val rotatedBefore = counter(REFRESH_METRIC, "rotated")
        val repeatedBefore = counter(REFRESH_METRIC, "repeated")
        clock.advance(Duration.ofMinutes(15))

        val first =
            post("/api/auth/refresh", device.accessCookie + device.refreshCookie, mapOf("User-Agent" to "(Macintosh) Chrome/1"))
        clock.advance(Duration.ofSeconds(10))
        val second = post("/api/auth/refresh", device.refreshCookie)

        assertEquals(listOf(204, 204), listOf(first.status, second.status))
        assertEquals("", first.body)
        assertEquals(first.cookie(REFRESH), second.cookie(REFRESH))
        assertNotEquals(device.refreshToken, first.cookie(REFRESH))
        listOf(first, second).forEach { assertEquals(200, me(it).status) }
        assertEquals(1.0, counter(REFRESH_METRIC, "rotated") - rotatedBefore)
        assertEquals(1.0, counter(REFRESH_METRIC, "repeated") - repeatedBefore)
        assertEquals(
            "Chrome on macOS",
            jdbcClient
                .sql("SELECT device_name FROM auth_sessions WHERE id = :id")
                .param("id", device.session.sessionId)
                .query(String::class.java)
                .single(),
        )

        assertEquals(204, post("/api/auth/refresh", mapOf(REFRESH to first.cookie(REFRESH)!!)).status)
    }

    @Test
    fun `cookies carry the documented attributes and are cleared with the same path`() {
        val refreshed = post("/api/auth/refresh", signIn().refreshCookie).setCookies.map { it.substringAfter(';') }
        val cleared = post("/api/auth/logout").setCookies

        assertEquals(2, refreshed.size)
        assertTrue(refreshed[0].startsWith(" Path=/; Max-Age=7776000;"), refreshed[0])
        assertTrue(refreshed[1].startsWith(" Path=/api/auth; Max-Age=7776000;"), refreshed[1])
        refreshed.forEach { assertTrue(it.endsWith("; HttpOnly; SameSite=Lax"), it) }
        assertEquals(
            listOf("CHERRYK_ACCESS=; Path=/; Max-Age=0", "CHERRYK_REFRESH=; Path=/api/auth; Max-Age=0"),
            cleared.map { it.substringBefore("; Expires") },
        )
    }

    @Test
    fun `an unusable refresh token is a 401 that clears both cookies`() {
        val unknownBefore = counter(REFRESH_METRIC, "unknown")
        val unknown = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
        listOf(emptyMap(), mapOf(REFRESH to unknown)).forEach { cookies ->
            assertSignedOut(post("/api/auth/refresh", cookies), "unauthorized")
        }

        // Malformed values never reach the database.
        faults.databaseDown = true
        listOf("x", "$unknown=", unknown.dropLast(1), "${unknown}A", unknown.dropLast(1) + "B").forEach {
            assertSignedOut(post("/api/auth/refresh", mapOf(REFRESH to it)), "unauthorized")
        }
        assertEquals(7.0, counter(REFRESH_METRIC, "unknown") - unknownBefore)
    }

    @Test
    fun `an expired session is a 401 that clears both cookies`() {
        val device = signIn()
        val before = counter(REFRESH_METRIC, "expired")
        clock.advance(Duration.ofDays(90))

        assertSignedOut(post("/api/auth/refresh", device.refreshCookie), "unauthorized")
        assertEquals(0, authSessions(device.session.userId))
        assertEquals(1.0, counter(REFRESH_METRIC, "expired") - before)
    }

    @Test
    fun `a reused token ends the session and says so`() {
        val device = signIn()
        val before = counter(REFRESH_METRIC, "reused")
        val renewed = post("/api/auth/refresh", device.refreshCookie)
        clock.advance(Duration.ofSeconds(10).plusNanos(1_000))

        val reused = post("/api/auth/refresh", device.refreshCookie)

        assertSignedOut(reused, "session_revoked")
        assertContains(reused.body, "For your security, please sign in again.")
        assertEquals(401, me(renewed).status)
        assertSignedOut(post("/api/auth/refresh", mapOf(REFRESH to renewed.cookie(REFRESH)!!)), "unauthorized")
        assertEquals(1.0, counter(REFRESH_METRIC, "reused") - before)
    }

    @Test
    fun `a refresh with a Bearer token is refused and changes nothing`() {
        val device = signIn()

        val reply = post("/api/auth/refresh", device.refreshCookie, device.bearer)

        assertEquals(401, reply.status)
        assertEquals(emptyList(), reply.setCookies)
        assertEquals(204, post("/api/auth/refresh", device.refreshCookie).status)
    }

    @Test
    fun `refresh and logout need a CSRF token and the refusal issues one`() {
        val device = signIn()
        listOf("/api/auth/refresh", "/api/auth/logout").forEach { path ->
            val refused = send("POST", path, device.accessCookie + device.refreshCookie)

            assertEquals(403, refused.status, path)
            assertEquals(listOf("XSRF-TOKEN"), refused.setCookies.map { it.substringBefore('=') }, path)
        }
        assertEquals(204, post("/api/auth/refresh", device.refreshCookie).status)
    }

    @Test
    fun `a refresh that cannot reach the database is a 503 reported once and keeps the cookies`() {
        val device = signIn()
        faults.databaseDown = true

        assertUnavailable(post("/api/auth/refresh", device.refreshCookie), 503, "auth_unavailable")

        assertEquals("/api/auth/refresh", reportedErrors().single().event["transaction"].stringValue())
        faults.clear()
        assertEquals(204, post("/api/auth/refresh", device.refreshCookie).status)
    }

    @Test
    fun `a commit without an answer is not a 503, so the client retries and recovers`() {
        LostCommit.entries.forEach { lost ->
            val device = signIn()
            faults.lostCommit = lost
            assertUnavailable(post("/api/auth/refresh", device.refreshCookie), 500, "server_error")
            faults.clear()
            clock.advance(Duration.ofMillis(500))

            val retried = post("/api/auth/refresh", device.refreshCookie)

            assertEquals(204, retried.status, lost.name)
            assertEquals(200, me(retried).status, lost.name)
        }
        // The same failure twice, which the hourly budget sends once.
        assertContains(reportedErrors().single().exceptionTypes, "UnconfirmedCommitException")
    }

    @Test
    fun `an unexpected failure is a 500, not a sign-out`() {
        val device = signIn()
        faults.onBegin = IllegalStateException("must-not-leak")

        listOf("/api/auth/refresh", "/api/auth/logout").forEach { path ->
            val reply = post(path, device.refreshCookie)
            assertEquals(500, reply.status, path)
            assertEquals(emptyList(), reply.setCookies, path)
            assertFalse(reply.body.contains("must-not-leak"), path)
        }
        assertEquals(2, reportedErrors().size)
    }

    @Test
    fun `a key change during the grace period is a 503 that keeps the session`() {
        val device = signIn()
        val before = counter(REFRESH_METRIC, "unavailable")
        assertIs<RefreshResult.Rotated>(
            sessions.refresh(RefreshToken.parse(device.refreshToken)!!, DeviceName.UNKNOWN),
        )
        // The stored token was derived with a key that is no longer configured.
        jdbcClient
            .sql("UPDATE auth_refresh_tokens SET token_hash = decode(repeat('ab', 32), 'hex') WHERE session_id = :id AND consumed_at IS NULL")
            .param("id", device.session.sessionId)
            .update()

        assertUnavailable(post("/api/auth/refresh", device.refreshCookie), 503, "auth_unavailable")

        assertEquals(1, authSessions(device.session.userId))
        assertEquals(1.0, counter(REFRESH_METRIC, "unavailable") - before)
        assertEquals(emptyList(), reportedErrors())
    }

    @Test
    fun `a logout finds the session by any refresh token or by the access token`() {
        val used: (SignedInDevice) -> Map<String, String> = {
            assertEquals(204, post("/api/auth/refresh", it.refreshCookie).status)
            clock.advance(Duration.ofMinutes(1))
            it.refreshCookie
        }
        mapOf<String, (SignedInDevice) -> Map<String, String>>(
            "current refresh token" to { it.refreshCookie },
            "used refresh token" to used,
            "access token only" to { it.accessCookie },
            "unusable refresh token and access token" to { it.accessCookie + mapOf(REFRESH to "x") },
        ).forEach { (case, cookies) ->
            val device = signIn()

            assertLoggedOut(post("/api/auth/logout", cookies(device)), case)

            assertEquals(0, authSessions(device.session.userId), case)
            assertEquals(listOf("signed_in", "signed_out"), events(device.session.userId), case)
        }
    }

    @Test
    fun `a logout that finds no session still clears the cookies`() {
        val device = signIn()
        clock.advance(Duration.ofMinutes(15))

        listOf(emptyMap(), device.accessCookie, mapOf(REFRESH to "x")).forEach { cookies ->
            assertLoggedOut(post("/api/auth/logout", cookies), cookies.keys.toString())
        }
        assertEquals(1, authSessions(device.session.userId), "an expired access token identifies nobody")
    }

    @Test
    fun `a logout with a Bearer token ends that session and not the one in the cookies`() {
        val bearer = signIn()
        val cookies = signIn()

        assertLoggedOut(post("/api/auth/logout", cookies.accessCookie + cookies.refreshCookie, bearer.bearer), "both")
        assertEquals(0, authSessions(bearer.session.userId))
        assertEquals(1, authSessions(cookies.session.userId))

        val alone = signIn()
        assertEquals(204, send("POST", "/api/auth/logout", headers = alone.bearer).status)
        assertEquals(401, post("/api/auth/logout", cookies.refreshCookie, alone.bearer).status)
        assertEquals(1, authSessions(cookies.session.userId))
    }

    @Test
    fun `a logout that cannot reach the database is a 503 and keeps the cookies`() {
        val device = signIn()
        faults.databaseDown = true

        assertUnavailable(post("/api/auth/logout", device.refreshCookie), 503, "auth_unavailable")

        assertEquals(1, reportedErrors().size)
        faults.clear()
        assertEquals(1, authSessions(device.session.userId))
    }

    @Test
    fun `a session cookie from before the token sign-in identifies nobody and ends with a logout`() {
        @Suppress("UNCHECKED_CAST")
        val repository = servletSessions as SessionRepository<Session>
        val session = repository.createSession()
        repository.save(session)
        try {
            val cookie = mapOf("CHERRYK_SESSION" to Base64.getEncoder().encodeToString(session.id.toByteArray()))

            val me = send("GET", "/api/v1/auth/me", cookie)
            assertEquals("""{"user":null}""", me.body)
            assertNull(me.cookie("CHERRYK_ACCESS"))
            assertEquals(401, send("GET", "/api/v1/quizzes/recommend", cookie).status)
            assertEquals(401, send("GET", "/api/v1/admin/access", cookie).status)
            assertEquals(
                session.lastAccessedTime.toEpochMilli(),
                jdbcClient
                    .sql("SELECT last_access_time FROM spring_session WHERE session_id = :id")
                    .param("id", session.id)
                    .query(Long::class.java)
                    .single(),
                "requests must not keep old sessions alive",
            )

            assertLoggedOut(post("/api/auth/logout", cookie), "old session")
            assertNull(repository.findById(session.id))
        } finally {
            repository.deleteById(session.id)
        }
    }

    @Test
    fun `an unreadable old session cookie does not break any page`() {
        // PostgreSQL rejects the decoded value, so looking the session up would fail.
        val cookie = mapOf("CHERRYK_SESSION" to "AA==")
        val device = signIn()

        assertEquals("""{"user":null}""", send("GET", "/api/v1/auth/me", cookie).body)
        assertEquals(200, send("GET", "/api/v1/auth/me", cookie + device.accessCookie).status)
        val refreshed = post("/api/auth/refresh", cookie + device.refreshCookie)
        assertEquals(204, refreshed.status)
        assertLoggedOut(post("/api/auth/logout", cookie + mapOf(REFRESH to refreshed.cookie(REFRESH)!!)), "logout")
        assertEquals(0, authSessions(device.session.userId))
        assertEquals(emptyList(), reportedErrors())
    }

    private fun me(renewed: Reply): Reply =
        send("GET", "/api/v1/auth/me", mapOf(ACCESS to assertNotNull(renewed.cookie(ACCESS))))

    private fun assertSignedOut(
        reply: Reply,
        code: String,
    ) {
        assertEquals(401, reply.status)
        assertContains(reply.body, """"code":"$code"""")
        assertEquals("", reply.cookie(ACCESS))
        assertEquals("", reply.cookie(REFRESH))
    }

    private fun assertLoggedOut(
        reply: Reply,
        case: String,
    ) {
        assertEquals(204, reply.status, case)
        assertEquals("", reply.cookie(ACCESS), case)
        assertEquals("", reply.cookie(REFRESH), case)
    }

    private fun assertUnavailable(
        reply: Reply,
        status: Int,
        code: String,
    ) {
        assertEquals(status, reply.status)
        assertContains(reply.body, """"code":"$code"""")
        assertEquals(emptyList(), reply.setCookies)
    }

    private companion object {
        const val ACCESS = "CHERRYK_ACCESS"
        const val REFRESH = "CHERRYK_REFRESH"
        const val REFRESH_METRIC = "cherryk.auth.refresh"
    }
}
