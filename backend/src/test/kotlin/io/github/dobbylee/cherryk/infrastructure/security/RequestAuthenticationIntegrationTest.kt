package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.RefreshToken
import io.github.dobbylee.cherryk.application.auth.SignInIdentity
import io.github.dobbylee.cherryk.application.auth.DeviceName
import io.github.dobbylee.cherryk.support.Reply
import io.github.dobbylee.cherryk.support.SignedInDevice
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import io.github.dobbylee.cherryk.support.TokenAuthTestConfiguration.Companion.SECRET_IN_MESSAGES
import io.github.dobbylee.cherryk.support.grantAdmin
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.ApplicationContext
import org.springframework.http.HttpMethod
import org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping
import java.net.Socket
import java.net.http.HttpRequest
import java.time.Duration
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RequestAuthenticationIntegrationTest(
    @Autowired private val accountDeletion: AccountDeletionService,
    @Autowired private val context: ApplicationContext,
) : TokenAuthIntegrationTest() {
    /** Every row of the CSRF table: credentials, then the answers to GET, POST without, and POST with a CSRF token. */
    @Test
    fun `the credentials of a request decide its CSRF check and its identity`() {
        val device = signIn()
        val wellFormedButWrong = mapOf("Authorization" to "Bearer ${device.accessToken.dropLast(4)}AAAA")
        val malformed = listOf("Bearer", "Bearer ", "bearer a b", "BEARER token,token").map { mapOf("Authorization" to it) }
        val basic = mapOf("Authorization" to "Basic dXNlcjpwYXNz")
        val oauthCookie = mapOf("CHERRYK_OAUTH" to "pending")
        val unusableAccess = mapOf("CHERRYK_ACCESS" to "expired")

        // Bearer alone
        assertAnswers(200, 400, 400, device.bearer)
        assertAnswers(200, 400, 400, mapOf("Authorization" to "bEaReR ${device.accessToken}"))
        assertAnswers(401, 401, 401, wellFormedButWrong)
        // Bearer with any authentication cookie, usable or not
        listOf(device.accessCookie, device.refreshCookie, oauthCookie, unusableAccess).forEach { cookies ->
            assertAnswers(200, 403, 400, device.bearer, cookies)
            assertAnswers(401, 403, 401, wellFormedButWrong, cookies)
            malformed.forEach { assertAnswers(401, 403, 401, it, cookies) }
        }
        // Malformed Bearer alone
        malformed.forEach { assertAnswers(401, 401, 401, it) }
        // Cookies, with no or another authorization scheme
        listOf(emptyMap(), basic).forEach { headers ->
            assertAnswers(200, 403, 400, headers, device.accessCookie)
            assertAnswers(401, 403, 401, headers, unusableAccess)
            assertAnswers(401, 403, 401, headers, device.refreshCookie)
            assertAnswers(401, 403, 401, headers, oauthCookie)
            assertAnswers(401, 401, 401, headers)
        }
    }

    @Test
    fun `a malformed Bearer header is not exempt from the CSRF check`() {
        // Over HTTP both the CSRF check and the token check answer 401 here.
        val matcher = CookieCsrfProtectionMatcher()
        val request = { authorization: String ->
            org.springframework.mock.web.MockHttpServletRequest("POST", "/any").apply { addHeader("Authorization", authorization) }
        }

        assertTrue(matcher.matches(request("Bearer a b")))
        assertFalse(matcher.matches(request("Bearer token")))
    }

    @Test
    fun `me separates never signed in, signed in, and needs a refresh`() {
        val device = signIn()

        assertEquals("""{"user":null}""", get("/api/v1/auth/me").also { assertEquals(200, it.status) }.body)
        assertEquals(
            """{"user":{"id":"${device.session.userId}","displayName":"Token learner","level":"beginner",""" +
                """"timeZone":"Europe/Paris","onboardingRequired":false}}""",
            get("/api/v1/auth/me", device.accessCookie).body,
        )

        clock.advance(Duration.ofMinutes(15))
        val expired = get("/api/v1/auth/me", device.accessCookie)
        assertEquals(401, expired.status)
        assertEquals(UNAUTHORIZED, expired.body)
        assertNull(expired.cookie("CHERRYK_ACCESS"), "the browser still needs the cookie to know it can refresh")
        // The browser drops XSRF-TOKEN when it closes, so a 401 must hand out the one the refresh needs.
        val csrf = assertNotNull(expired.cookie("XSRF-TOKEN"))
        val refreshed =
            send(
                "POST",
                "/api/auth/refresh",
                device.accessCookie + device.refreshCookie + mapOf("XSRF-TOKEN" to csrf),
                mapOf("X-XSRF-TOKEN" to csrf),
            )
        assertEquals(204, refreshed.status)
        assertEquals(200, get("/api/v1/auth/me", mapOf("CHERRYK_ACCESS" to refreshed.cookie("CHERRYK_ACCESS")!!)).status)
    }

    @Test
    fun `requests keep the CSRF token of the browser`() {
        assertEquals(emptyList(), send("GET", RECOMMEND, signIn().accessCookie + CSRF_COOKIE).setCookies)
    }

    @Test
    fun `an access token ends with its session, not with its own expiry`() {
        val endings =
            mapOf<String, (SignedInDevice) -> Unit>(
                "sign-out" to { assertEquals(204, post("/api/auth/logout", it.refreshCookie).status) },
                "revocation" to { assertTrue(sessions.revoke(it.session.userId, it.session.sessionId)) },
                "token reuse" to {
                    assertEquals(204, post("/api/auth/refresh", it.refreshCookie).status)
                    clock.advance(Duration.ofSeconds(11))
                    assertEquals(401, post("/api/auth/refresh", it.refreshCookie).status)
                },
                "another sign-in on the same browser" to {
                    val identity = SignInIdentity.Google(GOOGLE_ISSUER, "other", null, false)
                    sessions.signIn(createUser(), identity, DeviceName.UNKNOWN, RefreshToken.parse(it.refreshToken))
                },
                "account deletion" to { assertTrue(accountDeletion.delete(it.session.userId)) },
            )
        endings.forEach { (ending, end) ->
            val device = signIn()
            assertEquals(200, get(RECOMMEND, device.accessCookie).status, ending)

            end(device)

            assertEquals(401, get(RECOMMEND, device.accessCookie).status, ending)
            assertEquals(401, get(RECOMMEND, headers = device.bearer).status, ending)
            assertEquals(401, get("/api/v1/auth/me", device.accessCookie).status, ending)
        }
    }

    @Test
    fun `an expired session rejects an access token that has not expired`() {
        val device = signIn()
        val owner = device.session
        clock.advance(Duration.ofDays(90) - Duration.ofSeconds(1))
        assertEquals(200, get(RECOMMEND, access(owner.userId, owner.sessionId)).status)

        clock.advance(Duration.ofSeconds(1))
        assertEquals(401, get(RECOMMEND, access(owner.userId, owner.sessionId)).status)
    }

    @Test
    fun `a session belongs only to its user`() {
        val device = signIn()
        val other = signIn()

        assertEquals(401, get(RECOMMEND, access(other.session.userId, device.session.sessionId)).status)
    }

    @Test
    fun `a database failure is a 503 and reported once, but not for visitors`() {
        val device = signIn()
        faults.databaseDown = true

        listOf(get("/api/v1/auth/me", device.accessCookie), get(RECOMMEND, headers = device.bearer)).forEach { reply ->
            assertUnavailable(reply)
        }
        // Both requests failed the same way, which the hourly budget sends once.
        val report = reportedErrors().single()
        assertEquals("503", report.tag("http.status_code"))
        assertContains(report.exceptionTypes, "CannotGetJdbcConnectionException")
        listOf(device.accessToken, SECRET_IN_MESSAGES).forEach { assertFalse(report.raw.contains(it)) }

        assertEquals("""{"user":null}""", get("/api/v1/auth/me").body)
        assertEquals(401, get("/api/v1/auth/me", mapOf("CHERRYK_ACCESS" to "forged")).status)
        assertEquals(emptyList(), reportedErrors())
    }

    @Test
    fun `a failed role lookup is a 503 and reported once`() {
        val device = signIn().also { jdbcClient.grantAdmin(it.session.userId) }
        assertEquals(204, get(ADMIN_ACCESS, device.accessCookie).status)
        faults.roleLookupDown = true

        assertUnavailable(get(ADMIN_ACCESS, device.accessCookie))

        val report = reportedErrors().single()
        assertEquals("503", report.tag("http.status_code"))
        assertEquals(listOf("DataAccessResourceFailureException", "AdminRoleUnavailableException"), report.exceptionTypes)
        assertFalse(report.raw.contains(SECRET_IN_MESSAGES))
    }

    @Test
    fun `an admin role applies and ends with the next request`() {
        val device = signIn()
        assertEquals(401, get(ADMIN_ACCESS).status)
        val denied = get(ADMIN_ACCESS, device.accessCookie)
        assertEquals(403, denied.status)
        assertEquals("""{"error":{"code":"forbidden","message":"Access is not allowed."}}""", denied.body)

        jdbcClient.grantAdmin(device.session.userId)
        assertEquals(204, get(ADMIN_ACCESS, device.accessCookie).status)

        jdbcClient.sql("UPDATE user_roles SET revoked_at = now() WHERE user_id = :id").param("id", device.session.userId).update()
        assertEquals(403, get(ADMIN_ACCESS, device.accessCookie).status)
    }

    @Test
    fun `every registered endpoint outside the allowlist waits for the age confirmation`() {
        // An admin, so the missing confirmation is the only reason for a refusal.
        val userId = createUser(ageConfirmed = false).also(jdbcClient::grantAdmin)
        val answers =
            registeredRequests().associateWith { (method, path) ->
                send(method, path, headers = signIn(userId).bearer).let { "${it.status} ${it.body}" }
            }

        val blocked = answers.filterValues { it == ONBOARDING_REQUIRED }.keys
        assertEquals(
            setOf(
                "GET" to "/api/v1/auth/me",
                "POST" to "/api/auth/refresh",
                "POST" to "/api/auth/logout",
                "POST" to "/api/v1/account/onboarding",
                "POST" to "/api/v1/account/export",
                "POST" to "/api/v1/account/deletion",
            ),
            answers.keys - blocked,
        )
        assertTrue(blocked.size >= 15, "found only ${blocked.size} blocked endpoints")
    }

    @Test
    fun `the allowlist matches exact methods and paths, including endpoints that do not exist yet`() {
        val device = signIn(createUser(ageConfirmed = false))
        assertContains(get("/api/v1/auth/me", device.accessCookie).body, """"onboardingRequired":true""")

        // The onboarding and the deletion are refused because these requests have no body.
        mapOf("onboarding" to 400, "export" to 200, "deletion" to 400).forEach { (action, status) ->
            assertEquals(status, post("/api/v1/account/$action", device.accessCookie).status, action)
            listOf(get("/api/v1/account/$action", device.accessCookie), post("/api/v1/account/$action/x", device.accessCookie))
                .forEach { assertEquals(ONBOARDING_REQUIRED, "${it.status} ${it.body}", action) }
        }
        listOf("/api/v1/account", "/api/v1/account/sessions", "/api/v1/anything-new", "/error").forEach { path ->
            assertEquals(ONBOARDING_REQUIRED, get(path, device.accessCookie).let { "${it.status} ${it.body}" }, path)
        }
        assertEquals(204, post("/api/auth/logout", device.refreshCookie).status)
    }

    @Test
    fun `an upload with an expired token is a 401 that keeps the connection open`() {
        val device = signIn()
        clock.advance(Duration.ofMinutes(15))
        val upload = ByteArray(5 * 1024 * 1024)
        val headers =
            "Host: localhost\r\nCookie: CHERRYK_ACCESS=${device.accessToken}; XSRF-TOKEN=a\r\nX-XSRF-TOKEN: a\r\n" +
                "Content-Type: multipart/form-data; boundary=x\r\nContent-Length: ${upload.size}\r\n\r\n"

        // Like a proxy: sends the whole body before it reads, then reuses the connection.
        Socket("localhost", port).use { socket ->
            socket.soTimeout = 10_000
            val answers = socket.getInputStream().bufferedReader()
            repeat(2) {
                socket.getOutputStream().apply {
                    write("POST /api/v1/ocr/extract HTTP/1.1\r\n$headers".toByteArray())
                    write(upload)
                    flush()
                }
                val head = generateSequence { answers.readLine() }.takeWhile(String::isNotEmpty).toList()
                assertContains(head.first(), " 401")
                assertContains(head, "Content-Length: ${UNAUTHORIZED.length}")
                assertEquals(UNAUTHORIZED, UNAUTHORIZED.map { answers.read().toChar() }.joinToString(""))
            }
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `credentials never reach the log`(output: CapturedOutput) {
        val device = signIn()
        faults.databaseDown = true
        get("/api/v1/auth/me", device.accessCookie)
        post("/api/auth/refresh", device.refreshCookie)
        faults.clear()
        get(RECOMMEND, headers = mapOf("Authorization" to "Bearer ${device.accessToken}x"))

        listOf(device.accessToken, device.refreshToken).forEach { assertFalse(output.all.contains(it)) }
    }

    private fun get(
        path: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): Reply = send("GET", path, cookies, headers)

    private fun access(
        userId: Long,
        sessionId: Long,
    ) = mapOf("CHERRYK_ACCESS" to accessTokens.issue(userId, sessionId).value)

    /** An invalid attempt answers 400 once the learner is known, so nothing is written. */
    private fun assertAnswers(
        toGet: Int,
        toPostWithoutCsrf: Int,
        toPostWithCsrf: Int,
        headers: Map<String, String>,
        cookies: Map<String, String> = emptyMap(),
    ) {
        val json = mapOf("Content-Type" to "application/json")
        val body = { HttpRequest.BodyPublishers.ofString("{}") }
        val replies =
            listOf(
                send("GET", RECOMMEND, cookies, headers),
                send("POST", ATTEMPT, cookies, headers + json, body()),
                send("POST", ATTEMPT, cookies + CSRF_COOKIE, headers + json + CSRF_HEADER, body()),
            )
        assertEquals(
            listOf(toGet, toPostWithoutCsrf, toPostWithCsrf),
            replies.map(Reply::status),
            "headers=${headers.mapValues { it.value.take(12) }} cookies=${cookies.keys}",
        )
        if (toPostWithoutCsrf == 403) {
            assertContains(replies[1].body, """"code":"forbidden"""")
            assertNotNull(replies[1].cookie("XSRF-TOKEN"), "the retry needs a token")
        }
        replies.filter { it.status == 401 }.forEach { assertEquals(UNAUTHORIZED, it.body) }
    }

    private fun assertUnavailable(reply: Reply) {
        assertEquals(503, reply.status)
        assertEquals("""{"error":{"code":"auth_unavailable","message":"Authentication is unavailable."}}""", reply.body)
        assertNull(reply.cookie("CHERRYK_ACCESS"))
    }

    private fun registeredRequests(): Set<Pair<String, String>> =
        context
            .getBeansOfType(RequestMappingInfoHandlerMapping::class.java)
            .values
            .flatMap { it.handlerMethods.keys }
            .flatMap { mapping ->
                val methods = mapping.methodsCondition.methods.map { it.name }.ifEmpty { listOf(HttpMethod.GET.name()) }
                mapping.patternValues.flatMap { path -> methods.map { it to path.replace(Regex("\\{.*?}|\\*\\*"), "1") } }
            }.toSet()

    private companion object {
        const val RECOMMEND = "/api/v1/quizzes/recommend"
        const val ATTEMPT = "/api/v1/quizzes/attempt"
        const val ADMIN_ACCESS = "/api/v1/admin/access"
        const val UNAUTHORIZED = """{"error":{"code":"unauthorized","message":"Authentication required."}}"""
        const val ONBOARDING_REQUIRED =
            """403 {"error":{"code":"onboarding_required","message":"Finish setting up your account to continue."}}"""
    }
}
