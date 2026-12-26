package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.support.LostCommit
import io.github.dobbylee.cherryk.support.Reply
import io.github.dobbylee.cherryk.support.SignedInDevice
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import io.github.dobbylee.cherryk.support.csrf
import io.github.dobbylee.cherryk.support.signedIn
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AccountEndpointIntegrationTest(
    @Autowired private val context: WebApplicationContext,
) : TokenAuthIntegrationTest() {
    private val objectMapper = jacksonObjectMapper()
    private val fixtures = ClassPathResource("account.json").inputStream.use(objectMapper::readTree)

    @Test
    fun `an account shows its settings`() {
        val device = signIn()
        jdbcClient
            .sql(
                """
                UPDATE users
                SET email = 'cherry@example.com', image = 'https://example.com/a.png', created_at = '2026-07-24T00:00:00Z'
                WHERE id = :id
                """.trimIndent(),
            ).param("id", device.session.userId)
            .update()

        assertAnswer(
            200,
            """{"displayName":"Token learner","email":"cherry@example.com","image":"https://example.com/a.png",""" +
                """"level":"beginner","timeZone":"Europe/Paris","createdAt":"2026-07-24T00:00:00Z"}""",
            send("GET", ACCOUNT, device.accessCookie),
        )
    }

    @Test
    fun `an update changes only the given settings and applies to the next request`() {
        val device = signIn()

        val level = write("PATCH", ACCOUNT, device, """{"level":"intermediate"}""")
        assertEquals(listOf("intermediate", "Europe/Paris"), level.settings())

        // Browsers still report old names, which the service converts.
        repeat(2) {
            val timeZone = write("PATCH", ACCOUNT, device, """{"timeZone":"Asia/Calcutta"}""")
            assertEquals(listOf("intermediate", "Asia/Kolkata"), timeZone.settings())
        }

        val me = json(send("GET", ME, device.accessCookie))["user"]
        assertEquals("intermediate", me["level"].stringValue())
        assertEquals("Asia/Kolkata", me["timeZone"].stringValue())
    }

    @Test
    fun `invalid input is a 400 and changes nothing`() {
        val device = signIn()
        val newcomer = signIn(createUser(ageConfirmed = false))
        val notUsable = listOf("", "{", "null", "[]", "\"text\"")
        val zones = listOf("Mars/Base", "+09:00", " Europe/Paris", "\\u0000", "SystemV/PST8")
        val updates =
            fixtures["invalidAccountUpdateRequests"].values().map(JsonNode::toString) +
                zones.map { """{"level":"intermediate","timeZone":"$it"}""" }
        val userId = newcomer.session.userId
        // Only the fault of each fixture may be the reason for the 400.
        val onboardings =
            fixtures["invalidOnboardingRequests"].values().map { it.toString().replace(""""userId":"1"""", """"userId":"$userId"""") } +
                zones.map { """{"userId":"$userId","level":"intermediate","timeZone":"$it","age":"14_or_older"}""" }

        (updates + notUsable).forEach { assertInvalid(write("PATCH", ACCOUNT, device, it), it) }
        (onboardings + notUsable).forEach { assertInvalid(write("POST", ONBOARDING, newcomer, it), it) }
        assertInvalid(write("PATCH", ACCOUNT, device, """{"level":"intermediate"}""", "text/plain"), "text")

        assertEquals(listOf("beginner", "Europe/Paris"), send("GET", ACCOUNT, device.accessCookie).settings())
        assertNull(ageConfirmedAt(newcomer.session.userId))
        assertEquals(403, send("GET", ACCOUNT, newcomer.accessCookie).status)
    }

    @Test
    fun `onboarding opens the account and a repeat keeps the first confirmation time`() {
        val device = signIn(createUser(ageConfirmed = false))
        val userId = device.session.userId
        val request = onboardingRequest(userId)
        val blocked = listOf("GET" to ACCOUNT, "PATCH" to ACCOUNT, "GET" to SESSIONS, "DELETE" to "$SESSIONS/1")
        blocked.forEach { (method, path) ->
            val reply = write(method, path, device, """{"level":"beginner"}""")
            assertEquals(403, reply.status, "$method $path")
            assertContains(reply.body, """"code":"onboarding_required"""")
        }

        val first = write("POST", ONBOARDING, device, request)

        assertAnswer(
            200,
            """{"user":{"id":"$userId","displayName":"Token learner","level":"beginner",""" +
                """"timeZone":"Europe/Paris","onboardingRequired":false}}""",
            first,
        )
        assertEquals(first.body, send("GET", ME, device.accessCookie).body)
        assertEquals(200, send("GET", ACCOUNT, device.accessCookie).status)
        val confirmedAt = assertNotNull(ageConfirmedAt(userId))

        clock.advance(Duration.ofMinutes(1))
        val again = write("POST", ONBOARDING, device, onboardingRequest(userId, "Asia/Seoul"))
        assertEquals("Asia/Seoul", json(again)["user"]["timeZone"].stringValue())
        assertEquals(confirmedAt, ageConfirmedAt(userId))
    }

    @Test
    fun `onboarding for the account of another tab changes neither account`() {
        val shown = signIn(createUser(ageConfirmed = false))
        val signedIn = signIn(createUser(ageConfirmed = false))
        val userIds = listOf(shown.session.userId, signedIn.session.userId)
        val before = userIds.map(::accountRow)

        listOf(userIds.first().toString(), "9".repeat(30)).forEach { shownUserId ->
            val reply = write("POST", ONBOARDING, signedIn, onboardingRequest(shownUserId, "Asia/Seoul"))

            assertAnswer(
                409,
                """{"error":{"code":"account_changed",""" +
                    """"message":"You are now signed in with a different account. Nothing was saved."}}""",
                reply,
            )
            assertEquals(emptyList(), reply.setCookies)
        }

        assertEquals(before, userIds.map(::accountRow))
        assertEquals(listOf(null, null), userIds.map(::ageConfirmedAt))
        assertEquals(200, write("POST", ONBOARDING, signedIn, onboardingRequest(userIds.last())).status)
    }

    @Test
    fun `an update for an account that is not signed in changes neither account`() {
        val device = signIn()
        val shownUserId = createUser()
        val userIds = listOf(device.session.userId, shownUserId)
        val before = userIds.map(::accountRow)

        assertAnswer(
            409,
            """{"error":{"code":"account_changed",""" +
                """"message":"You are now signed in with a different account. Nothing was saved."}}""",
            write("PATCH", ACCOUNT, device, """{"userId":"$shownUserId","timeZone":"Asia/Seoul"}"""),
        )
        assertEquals(before, userIds.map(::accountRow))

        val saved = write("PATCH", ACCOUNT, device, """{"userId":"${device.session.userId}","timeZone":"Asia/Seoul"}""")
        assertEquals(listOf("beginner", "Asia/Seoul"), saved.settings())
    }

    @Test
    fun `the device list holds the learner's own devices and marks the current one`() {
        val userId = createUser()
        val signedInAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val older = signIn(userId)
        clock.advance(Duration.ofMinutes(1))
        val newer = signIn(userId)
        signIn()
        val expired = signIn(userId)
        jdbcClient
            .sql("UPDATE auth_sessions SET last_used_at = :now::timestamptz - interval '1 day', expires_at = :now WHERE id = :id")
            .param("now", OffsetDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC))
            .param("id", expired.session.sessionId)
            .update()
        val newerSignedInAt = signedInAt.plusSeconds(60)

        assertAnswer(
            200,
            """{"sessions":[""" +
                """{"id":"${newer.session.sessionId}","deviceName":"Unknown device","createdAt":"$newerSignedInAt",""" +
                """"lastUsedAt":"$newerSignedInAt","current":false},""" +
                """{"id":"${older.session.sessionId}","deviceName":"Unknown device","createdAt":"$signedInAt",""" +
                """"lastUsedAt":"$signedInAt","current":true}]}""",
            send("GET", SESSIONS, older.accessCookie),
        )

        // A refresh is a use, so the device moves to the top.
        clock.advance(Duration.ofMinutes(1))
        post("/api/auth/refresh", older.refreshCookie, mapOf("User-Agent" to "(Macintosh) Chrome/1"))
        val refreshed = json(send("GET", SESSIONS, newer.accessCookie))["sessions"].values().first()
        assertEquals(older.session.sessionId.toString(), refreshed["id"].stringValue())
        assertEquals("Chrome on macOS", refreshed["deviceName"].stringValue())
        assertEquals(signedInAt.plusSeconds(120).toString(), refreshed["lastUsedAt"].stringValue())
        assertEquals(false, refreshed["current"].booleanValue())
    }

    @Test
    fun `a remote sign-out ends the access token of that device at once`() {
        val userId = createUser()
        val current = signIn(userId)
        val lost = signIn(userId)
        assertEquals(200, send("GET", RECOMMEND, lost.accessCookie).status)

        val reply = revoke(current, lost.session.sessionId)

        assertEquals(204, reply.status)
        assertEquals("", reply.body)
        assertEquals(emptyList(), reply.setCookies, "this browser stays signed in")
        assertEquals(401, send("GET", RECOMMEND, lost.accessCookie).status)
        assertEquals(401, send("GET", RECOMMEND, headers = lost.bearer).status)
        assertEquals(401, post("/api/auth/refresh", lost.refreshCookie).status)
        assertEquals(200, send("GET", RECOMMEND, current.accessCookie).status)
        assertEquals(listOf("signed_in", "signed_in", "session_revoked"), events(userId))

        assertNotFound(revoke(current, lost.session.sessionId), "repeat")
        assertEquals(3, events(userId).size)
    }

    @Test
    fun `signing out the current device clears its cookies`() {
        val device = signIn()

        val reply = revoke(device, device.session.sessionId)

        assertEquals(204, reply.status)
        assertEquals(
            listOf("CHERRYK_ACCESS=; Path=/; Max-Age=0", "CHERRYK_REFRESH=; Path=/api/auth; Max-Age=0"),
            reply.setCookies.map { it.substringBefore("; Expires") },
        )
        assertEquals(401, revoke(device, device.session.sessionId).status)
        assertEquals(0, authSessions(device.session.userId))

        val bearer = signIn()
        assertEquals(204, send("DELETE", "$SESSIONS/${bearer.session.sessionId}", headers = bearer.bearer).status)
        assertEquals(401, send("GET", ME, headers = bearer.bearer).status)
    }

    @Test
    fun `another learner's session looks like one that does not exist`() {
        val device = signIn()
        val other = signIn()

        assertNotFound(revoke(device, other.session.sessionId), "another learner")
        listOf("0", "-1", "01", "abc", "1.0", "٣", Long.MAX_VALUE.toString(), "9223372036854775808").forEach {
            assertNotFound(write("DELETE", "$SESSIONS/${URLEncoder.encode(it, Charsets.UTF_8)}", device), it)
        }

        assertEquals(200, send("GET", RECOMMEND, other.accessCookie).status)
        assertEquals(1, authSessions(device.session.userId))
        assertEquals(listOf("signed_in"), events(other.session.userId))
    }

    @Test
    fun `every endpoint needs a sign-in and every change a CSRF token`() {
        val device = signIn()
        val json = mapOf("Content-Type" to "application/json")
        val requests = CHANGES + listOf(Triple("GET", ACCOUNT, ""), Triple("GET", SESSIONS, ""))

        requests.forEach { (method, path, body) ->
            val signedOut = send(method, path, CSRF_COOKIE, json + CSRF_HEADER, HttpRequest.BodyPublishers.ofString(body))
            assertEquals(401, signedOut.status, "$method $path")
        }
        CHANGES.forEach { (method, path, body) ->
            val refused = send(method, path, device.accessCookie, json, HttpRequest.BodyPublishers.ofString(body))
            assertEquals(403, refused.status, "$method $path")
            assertContains(refused.body, """"code":"forbidden"""")
        }
        assertEquals(listOf("beginner", "Europe/Paris"), send("GET", ACCOUNT, device.accessCookie).settings())
    }

    @Test
    fun `a database failure after the sign-in check is a 503 that keeps the cookies`() {
        val requests = CHANGES + listOf(Triple("GET", ACCOUNT, ""), Triple("GET", SESSIONS, ""))
        requests.forEach { (method, path, body) ->
            val device = signIn()
            faults.connectionsLeft = 1

            val reply =
                write(
                    method,
                    path.replace("/1", "/${device.session.sessionId}"),
                    device,
                    body.replace("USER_ID", device.session.userId.toString()),
                )

            assertEquals(503, reply.status, "$method $path")
            assertContains(reply.body, """"code":"auth_unavailable"""")
            assertEquals(emptyList(), reply.setCookies, "$method $path")
            assertEquals(1, reportedErrors().size, "$method $path")
            faults.clear()
            assertEquals(200, send("GET", ME, device.accessCookie).status, "$method $path")
        }
    }

    @Test
    fun `a sign-out without a confirmed commit keeps the cookies`() {
        val device = signIn()
        faults.lostCommit = LostCommit.NOT_STORED

        val reply = revoke(device, device.session.sessionId)

        assertEquals(500, reply.status)
        assertEquals(emptyList(), reply.setCookies)
        faults.clear()
        assertEquals(204, revoke(device, device.session.sessionId).status)
    }

    @Test
    fun `an account deleted during the request is signed out, and no answer is cached`() {
        val mockMvc =
            MockMvcBuilders
                .webAppContextSetup(context)
                .apply<DefaultMockMvcBuilder>(springSecurity())
                .build()
        val answer = { userId: Long, method: String, path: String, body: String ->
            mockMvc
                .perform(
                    request(HttpMethod.valueOf(method), path)
                        .with(signedIn(userId))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body),
                ).andReturn()
                .response
        }

        listOf(
            Triple("GET", ACCOUNT, ""),
            Triple("PATCH", ACCOUNT, """{"level":"beginner"}"""),
            Triple("POST", ONBOARDING, onboardingRequest(Long.MAX_VALUE)),
        ).forEach { (method, path, body) ->
            val response = answer(Long.MAX_VALUE, method, path, body)
            assertEquals(401, response.status, "$method $path")
            assertContains(response.contentAsString, """"code":"unauthorized"""")
        }
        val userId = createUser()
        listOf(ACCOUNT, SESSIONS).forEach { path ->
            val response = answer(userId, "GET", path, "")
            assertEquals(200, response.status, path)
            assertContains(response.getHeader(HttpHeaders.CACHE_CONTROL).orEmpty(), "no-store", message = path)
        }
    }

    private fun revoke(
        device: SignedInDevice,
        sessionId: Long,
    ) = write("DELETE", "$SESSIONS/$sessionId", device)

    /** Sends a change the way the web client does. */
    private fun write(
        method: String,
        path: String,
        device: SignedInDevice,
        body: String = "",
        contentType: String = "application/json",
    ) = send(
        method,
        path,
        device.accessCookie + CSRF_COOKIE,
        CSRF_HEADER + mapOf("Content-Type" to contentType),
        HttpRequest.BodyPublishers.ofString(body),
    )

    private fun onboardingRequest(
        userId: Any,
        timeZone: String = "Europe/Paris",
    ) = """{"userId":"$userId","level":"beginner","timeZone":"$timeZone","age":"14_or_older"}"""

    private fun accountRow(userId: Long): Map<String, Any?> =
        jdbcClient
            .sql("SELECT * FROM users WHERE id = :id")
            .param("id", userId)
            .query()
            .singleRow()

    private fun ageConfirmedAt(userId: Long): OffsetDateTime? =
        jdbcClient
            .sql("SELECT age_confirmed_at FROM users WHERE id = :id")
            .param("id", userId)
            .query { resultSet, _ -> listOf(resultSet.getObject(1, OffsetDateTime::class.java)) }
            .single()
            .single()

    private fun json(reply: Reply): JsonNode {
        assertEquals(200, reply.status, reply.body)
        return objectMapper.readTree(reply.body)
    }

    private fun Reply.settings(): List<String> =
        json(this).let { listOf(it["level"].stringValue(), it["timeZone"].stringValue()) }

    private fun assertAnswer(
        status: Int,
        body: String,
        reply: Reply,
    ) = assertEquals("$status $body", "${reply.status} ${reply.body}")

    private fun assertInvalid(
        reply: Reply,
        case: String,
    ) {
        assertEquals(400, reply.status, case)
        assertContains(reply.body, """"code":"invalid_request"""", message = case)
    }

    private fun assertNotFound(
        reply: Reply,
        case: String,
    ) {
        assertEquals(404, reply.status, case)
        assertEquals("""{"error":{"code":"session_not_found","message":"Device session was not found."}}""", reply.body, case)
        assertEquals(emptyList(), reply.setCookies, case)
    }

    private companion object {
        const val ME = "/api/v1/auth/me"
        const val RECOMMEND = "/api/v1/quizzes/recommend"
        const val ACCOUNT = "/api/v1/account"
        const val ONBOARDING = "/api/v1/account/onboarding"
        const val SESSIONS = "/api/v1/account/sessions"
        val CHANGES =
            listOf(
                Triple("PATCH", ACCOUNT, """{"level":"intermediate"}"""),
                Triple("POST", ONBOARDING, """{"userId":"USER_ID","level":"intermediate","timeZone":"Asia/Seoul","age":"14_or_older"}"""),
                Triple("DELETE", "$SESSIONS/1", ""),
            )
    }
}
