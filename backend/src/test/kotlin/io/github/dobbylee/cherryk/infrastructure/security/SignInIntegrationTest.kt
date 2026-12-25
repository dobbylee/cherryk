package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.support.LISTED_ADMIN_EMAIL
import io.github.dobbylee.cherryk.support.TestBrowser
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import java.util.Base64
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What a Google login leaves behind once the provider has confirmed the learner. */
class SignInIntegrationTest(
    @Autowired sessionRepository: SessionRepository<*>,
) : TokenAuthIntegrationTest() {
    @Suppress("UNCHECKED_CAST")
    private val servletSessions = sessionRepository as SessionRepository<Session>

    @Test
    fun `a login opens a device session that refreshes and signs out`() {
        val browser = TestBrowser(port)
        val before = counter(SIGN_IN_METRIC, "succeeded")
        browser.get("/api/v1/auth/me")
        val csrfToken = assertNotNull(browser.cookie("XSRF-TOKEN"))
        browser.login()
        assertNotEquals(csrfToken, browser.cookie("XSRF-TOKEN"))

        assertEquals(1.0, counter(SIGN_IN_METRIC, "succeeded") - before)
        val me = browser.get("/api/v1/auth/me").body()
        assertContains(me, """"id":"${userId()}","displayName":"Fake provider learner"""")
        assertContains(me, """"timeZone":null,"onboardingRequired":true""")
        assertEquals("google", loginMethod())

        assertEquals(204, browser.post("/api/auth/refresh").statusCode())
        assertEquals(200, browser.get("/api/v1/auth/me").statusCode())
        assertEquals(204, browser.post("/api/auth/logout").statusCode())
        assertNull(browser.cookie("CHERRYK_ACCESS"))
        assertNull(browser.cookie("CHERRYK_REFRESH"))
        assertEquals("""{"user":null}""", browser.get("/api/v1/auth/me").body())
        assertEquals(listOf("signed_in", "signed_out"), events(userId()))
    }

    @Test
    fun `a login on the same browser replaces its session, also after another learner`() {
        val browser = TestBrowser(port)
        browser.login()
        val firstUser = userId()
        val firstAccess = mapOf("CHERRYK_ACCESS" to assertNotNull(browser.cookie("CHERRYK_ACCESS")))
        browser.login()
        assertEquals(1, authSessions(firstUser))
        assertEquals(401, send("GET", "/api/v1/auth/me", firstAccess).status)

        google.reset()
        browser.login()
        assertEquals(0, authSessions(firstUser))
        assertEquals(1, authSessions(userId()))
    }

    @Test
    fun `a login removes the sessions the learner had before the token sign-in`() {
        val browser = TestBrowser(port)
        browser.login()
        val ids = listOf(google.subject, "someone-else-${UUID.randomUUID()}").associateWith { UUID.randomUUID().toString() }
        ids.forEach { (principal, id) ->
            jdbcClient
                .sql(
                    """
                    INSERT INTO spring_session (primary_id, session_id, creation_time, last_access_time,
                                                max_inactive_interval, expiry_time, principal_name)
                    VALUES (:id, :id, 0, 0, 1, 9000000000000, :principal)
                    """.trimIndent(),
                ).param("id", id)
                .param("principal", principal)
                .update()
        }
        try {
            browser.login()

            assertEquals(ids.values.drop(1).toSet(), servletSessions() intersect ids.values.toSet())
        } finally {
            jdbcClient.sql("DELETE FROM spring_session WHERE primary_id IN (:ids)").param("ids", ids.values).update()
        }
    }

    @Test
    fun `a login ends the old session of the browser even when it belongs to someone else`() {
        val session = servletSessions.createSession()
        servletSessions.save(session)
        try {
            val browser = TestBrowser(port)
            browser.setCookie("CHERRYK_SESSION", Base64.getEncoder().encodeToString(session.id.toByteArray()), "/")

            browser.login()

            assertNull(servletSessions.findById(session.id))
            assertNotNull(browser.cookie("CHERRYK_ACCESS"))
        } finally {
            servletSessions.deleteById(session.id)
        }
    }

    @Test
    fun `a login succeeds with an old session cookie that cannot be looked up`() {
        val browser = TestBrowser(port)
        browser.setCookie("CHERRYK_SESSION", "AA==", "/")

        browser.login()

        assertEquals(200, browser.get("/api/v1/auth/me").statusCode())
        assertEquals(1, authSessions(userId()))
    }

    @Test
    fun `only claims signed by Google earn the first admin role`() {
        // The user info response still confirms the listed address in every case.
        google.email = LISTED_ADMIN_EMAIL
        listOf(
            mapOf("email_verified" to null),
            mapOf("email_verified" to false),
            mapOf("email" to null),
            mapOf("email" to "learner@example.com"),
        ).forEach { idToken ->
            google.idTokenOnly = idToken
            val browser = TestBrowser(port).also { it.login() }
            confirmAge()
            assertEquals(403, browser.get("/api/v1/admin/access").statusCode(), idToken.toString())
        }
        assertEquals(0, count("SELECT count(*) FROM user_roles WHERE user_id = :id", userId()))

        google.idTokenOnly = emptyMap()
        val browser = TestBrowser(port).also { it.login() }
        assertEquals(204, browser.get("/api/v1/admin/access").statusCode())
        assertEquals(1, events(userId()).count { it == "admin_granted" })

        // Revoked while the address is still listed.
        jdbcClient.sql("UPDATE user_roles SET revoked_at = now() WHERE user_id = :id").param("id", userId()).update()
        browser.login()
        assertEquals(403, browser.get("/api/v1/admin/access").statusCode())
        jdbcClient.sql("DELETE FROM users WHERE id = :id").param("id", userId()).update()
    }

    @Test
    fun `a cancelled login counts as rejected`() {
        val before = counter(SIGN_IN_METRIC, "rejected")
        val browser = TestBrowser(port)
        val state = assertNotNull(browser.startLogin().rawQuery.split('&').single { it.startsWith("state=") })

        assertEquals(FAILED, browser.follow(browser.uri("/api/auth/callback/google?error=access_denied&$state")))
        assertEquals(1.0, counter(SIGN_IN_METRIC, "rejected") - before)
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a login we could not store leaves no cookie, counts as failed, and logs only types`(output: CapturedOutput) {
        val before = counter(SIGN_IN_METRIC, "failed")
        listOf("account", "device session").forEach { step ->
            val browser = TestBrowser(port)
            val callback = browser.visit(browser.startLogin())
            if (step == "account") {
                faults.databaseDown = true
            } else {
                // The account is stored first, so only the sign-in itself fails.
                jdbcClient.sql("ALTER TABLE auth_events ADD CONSTRAINT test_sign_in_failure CHECK (event_type <> 'signed_in') NOT VALID").update()
            }
            try {
                assertEquals(FAILED, browser.follow(callback), step)
            } finally {
                faults.clear()
                jdbcClient.sql("ALTER TABLE auth_events DROP CONSTRAINT IF EXISTS test_sign_in_failure").update()
            }
            listOf("CHERRYK_ACCESS", "CHERRYK_REFRESH").forEach { assertNull(browser.cookie(it), step) }
        }

        assertEquals(2.0, counter(SIGN_IN_METRIC, "failed") - before)
        assertEquals(0, authSessions(userId()))
        assertContains(output.all, "A login failed (AuthenticationServiceException")
        assertFalse(output.all.contains(google.email))
    }

    private fun TestBrowser.login() = assertEquals("/?", finishLogin(startLogin()))

    private fun userId(): Long =
        jdbcClient
            .sql("SELECT user_id FROM user_identities WHERE subject = :subject")
            .param("subject", google.subject)
            .query(Long::class.java)
            .single()

    private fun confirmAge() =
        jdbcClient.sql("UPDATE users SET age_confirmed_at = now() WHERE id = :id").param("id", userId()).update()

    private fun loginMethod(): String =
        jdbcClient
            .sql("SELECT login_method FROM auth_sessions WHERE user_id = :id")
            .param("id", userId())
            .query(String::class.java)
            .single()

    private companion object {
        const val SIGN_IN_METRIC = "cherryk.auth.sign_in"
        const val FAILED = "/?authError=login_failed"
    }
}
