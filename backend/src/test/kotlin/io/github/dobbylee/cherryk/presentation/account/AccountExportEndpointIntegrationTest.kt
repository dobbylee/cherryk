package io.github.dobbylee.cherryk.presentation.account

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.application.account.AccountDataExportService
import io.github.dobbylee.cherryk.application.account.ExportedCorrection
import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.support.FullAccount
import io.github.dobbylee.cherryk.support.LostCommit
import io.github.dobbylee.cherryk.support.RequestHooksConfiguration
import io.github.dobbylee.cherryk.support.SignedInDevice
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import io.github.dobbylee.cherryk.support.UserOwnedTables
import io.github.dobbylee.cherryk.support.deleteFullAccounts
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.transaction.CannotCreateTransactionException
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Shares its application context with AccountDeletionEndpointIntegrationTest.
@Import(RequestHooksConfiguration::class)
class AccountExportEndpointIntegrationTest(
    @Autowired private val exports: AccountDataExportService,
    @Autowired private val deletion: AccountDeletionService,
    @Autowired dataSource: DataSource,
) : TokenAuthIntegrationTest() {
    private val pool = (dataSource as DelegatingDataSource).targetDataSource as HikariDataSource
    private val objectMapper = jacksonObjectMapper()

    @AfterEach
    fun deleteAccounts() = jdbcClient.deleteFullAccounts()

    @Test
    fun `the file holds a section for every table that belongs to an account, or the table is excluded`() {
        val tables = UserOwnedTables.read(jdbcClient, emptyMap()).tables
        assertEquals(tables, SECTIONS.keys + EXCLUDED_TABLES.keys)
        assertEquals(emptySet(), SECTIONS.keys intersect EXCLUDED_TABLES.keys)

        val file = export(signIn(filledAccount().userId))

        SECTIONS.forEach { (table, path) ->
            val section = path.split('.').fold(listOf(file)) { nodes, name -> nodes.flatMap { it[name].elements() } }
            assertTrue(section.isNotEmpty(), "$path must show the rows of $table")
        }
        // The fixture is the format the TypeScript contract accepts.
        val fixture = ClassPathResource("account-data.json").inputStream.use(objectMapper::readTree)
        assertEquals(fields(fixture["accountDataFile"]), fields(file))
    }

    @Test
    fun `the file holds the records of the learner and nothing of anyone else`() {
        val other = filledAccount()
        val account = filledAccount()
        val device = signIn(account.userId)

        val text = download(device).body()
        val file = objectMapper.readTree(text)

        assertFalse(text.contains(other.marker))
        val name = account.marker
        assertEquals("${account.userId}", file["account"]["id"].stringValue())
        assertEquals("$name name", file["account"]["displayName"].stringValue())
        assertEquals("$name@example.com", file["account"]["email"].stringValue())
        assertEquals("Europe/Paris", file["account"]["timeZone"].stringValue())
        assertTrue(file["account"]["ageConfirmedAt"].isString)
        assertEquals(listOf("token-${account.userId}"), file["identities"].values().map { it["subject"].stringValue() })
        assertEquals(listOf("$name device", "Unknown device"), file["devices"].values().map { it["deviceName"].stringValue() })
        assertEquals("$name original", file["corrections"].single()["originalText"].stringValue())
        // The second mistake has no stored category.
        assertEquals(
            listOf("missing_word particles", "honorific politeness_style"),
            file["corrections"].single()["mistakes"].values().map { "${it["tag"].stringValue()} ${it["category"].stringValue()}" },
        )
        assertEquals(
            listOf("$name quiz-1-choice-1 false", "$name quiz-2-choice-2 true"),
            file["quizAttempts"].values().map { "${it["selectedChoice"].stringValue()} ${it["isCorrect"].booleanValue()}" },
        )
        // Counted for this account only: a query without its user condition would find more.
        mapOf(
            "roles" to 1,
            "securityEvents" to 3,
            "tagStats" to 1,
            "learningActivities" to 3,
            "dailyUsage" to 1,
            "usageRequests" to 1,
        ).forEach { (section, size) -> assertEquals(size, file[section].size(), section) }
    }

    @Test
    fun `the file holds no credential and nothing that reveals an answer the learner did not pick`() {
        val account = filledAccount()
        val device = signIn(account.userId)

        val text = download(device).body()

        val hashes = account.tokenHashes.map(HexFormat.of()::parseHex)
        val encoders = listOf(Base64.getEncoder().withoutPadding(), Base64.getUrlEncoder().withoutPadding())
        (account.tokenHashes + hashes.flatMap { hash -> encoders.map { it.encodeToString(hash) } })
            .plus(listOf(device.accessToken, device.refreshToken, "spring_session", "operator"))
            .forEach { assertFalse(text.contains(it), it) }

        val selected = setOf("${account.marker} quiz-1-choice-1", "${account.marker} quiz-2-choice-2")
        val shown = Regex("""${account.marker} quiz-\d-choice-\d""").findAll(text).map { it.value }.toSet()
        assertEquals(selected, shown)
        listOf("answer-explanation", "particle_other", "omission").forEach { assertFalse(text.contains(it), it) }
    }

    @Test
    fun `the download is an attachment that nothing stores and is recorded as an event`() {
        // Also possible before the age confirmation.
        val device = signIn(createUser(ageConfirmed = false))

        val response = download(device)

        assertEquals(200, response.statusCode())
        val headers = response.headers()
        assertEquals("application/json", headers.firstValue("Content-Type").get())
        assertEquals("attachment; filename=\"cherryk-data.json\"", headers.firstValue("Content-Disposition").get())
        assertEquals(listOf("no-store"), headers.allValues("Cache-Control"))
        assertEquals(listOf("signed_in", "data_exported"), events(device.session.userId))
        val recorded = objectMapper.readTree(response.body())["securityEvents"].last()
        assertEquals("data_exported", recorded["type"].stringValue())
        assertEquals("${device.session.sessionId}", recorded["deviceId"].stringValue())
    }

    @Test
    fun `a sixth download within an hour is refused, also when all are sent at once`() {
        val device = signIn()
        val replies = List(7) { CompletableFuture.supplyAsync { download(device) } }.map { it.get(20, TimeUnit.SECONDS) }
        assertEquals(mapOf(200 to 5, 429 to 2), replies.groupingBy { it.statusCode() }.eachCount())
        replies.filter { it.statusCode() == 429 }.forEach { refused ->
            assertEquals(
                """{"error":{"code":"rate_limited","message":"You can download your data up to 5 times an hour. Please try again later."}}""",
                refused.body(),
            )
            assertEquals("3600", refused.headers().firstValue("Retry-After").get())
            assertNull(refused.headers().firstValue("Content-Disposition").orElse(null))
        }
        assertEquals(5, events(device.session.userId).count { it == "data_exported" })
        assertEquals(200, download(signIn()).statusCode(), "the limit is per account")

        // An earlier refusal does not count and does not extend the wait.
        clock.advance(Duration.ofHours(1) - Duration.ofSeconds(1))
        assertEquals(429, download(signIn(device.session.userId)).statusCode())
        clock.advance(Duration.ofSeconds(1))
        assertEquals(200, download(signIn(device.session.userId)).statusCode())
    }

    @Test
    fun `a file is not sent when it could not be recorded`() {
        val device = signIn()
        val expected = listOf(503 to { faults.onBegin = CannotCreateTransactionException("simulated") }) +
            LostCommit.entries.map { 500 to { faults.lostCommit = it } }
        expected.forEach { (status, fail) ->
            fail()
            val response = download(device)
            faults.clear()

            assertEquals(status, response.statusCode())
            assertTrue(response.body().startsWith("""{"error":"""), response.body())
            assertNull(response.headers().firstValue("Content-Disposition").orElse(null))
        }
    }

    @Test
    fun `a failure before the first bytes are sent is a plain error`() {
        val device = signIn()
        jdbcClient.sql("ALTER TABLE usage_reservations RENAME TO usage_reservations_hidden").update()
        val response =
            try {
                download(device)
            } finally {
                jdbcClient.sql("ALTER TABLE usage_reservations_hidden RENAME TO usage_reservations").update()
            }

        assertEquals(503, response.statusCode())
        assertEquals("""{"error":{"code":"auth_unavailable","message":"Authentication is unavailable."}}""", response.body())
        assertNull(response.headers().firstValue("Content-Disposition").orElse(null))
        assertEquals("503", reportedErrors().single().tag("http.status_code"))
    }

    @Test
    fun `a large account is read page by page without holding a connection`() {
        val account = FullAccount(jdbcClient, createUser()).apply { addCorrections(count = 450, length = 10) }
        val expected =
            jdbcClient
                .sql("SELECT id::text FROM corrections WHERE user_id = :userId ORDER BY id")
                .param("userId", account.userId)
                .query(String::class.java)
                .list()
        val found = mutableListOf<ExportedCorrection>()

        exports.export(signIn(account.userId).session) { data ->
            data.sections.getValue("corrections").forEach {
                assertEquals(0, pool.hikariPoolMXBean.activeConnections)
                found += it as ExportedCorrection
            }
        }

        assertEquals(expected, found.map(ExportedCorrection::id))
        found.forEach { assertEquals(listOf(it.id), it.mistakes.map { mistake -> mistake.originalPart }) }
    }

    /** A complete response would tell the browser that it has all of the data. */
    @Test
    fun `a download that fails halfway breaks off instead of looking complete`() {
        val interruptions =
            mapOf<String, (SignedInDevice) -> Unit>(
                "database failure" to { faults.databaseDown = true },
                "account deletion" to { assertTrue(deletion.delete(it.session.userId)) },
            )
        interruptions.forEach { (name, interrupt) ->
            val device = signInToHugeAccount()
            startDownload(device).use { body ->
                interrupt(device)
                assertFailsWith<IOException>(name) { body.copyTo(OutputStream.nullOutputStream()) }
            }
            faults.clear()
            assertContains(reportedErrors().single().exceptionTypes, "IncompleteExportException", name)
        }
    }

    @Test
    fun `a download that the learner cancels is not reported as an error`() {
        startDownload(signInToHugeAccount()).close()

        assertEquals(emptyList(), reportedErrors())
    }

    /** Has far more data than the socket buffers hold, so the server waits for the reader. */
    private fun signInToHugeAccount(): SignedInDevice {
        val account = FullAccount(jdbcClient, createUser()).apply { addCorrections(count = 2_000, length = 4_000) }
        return signIn(account.userId)
    }

    /** Reads only the first bytes. */
    private fun startDownload(device: SignedInDevice): InputStream {
        val response = open(device, HttpResponse.BodyHandlers.ofInputStream())
        assertEquals(200, response.statusCode())
        assertContains(response.body().readNBytes(100).decodeToString(), """"schemaVersion":1""")
        return response.body()
    }

    private fun filledAccount() = FullAccount(jdbcClient, createUser()).fill()

    private fun export(device: SignedInDevice): JsonNode = objectMapper.readTree(download(device).body())

    private fun download(device: SignedInDevice) = open(device, HttpResponse.BodyHandlers.ofString())

    private fun <T> open(
        device: SignedInDevice,
        handler: HttpResponse.BodyHandler<T>,
    ): HttpResponse<T> {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:$port/api/v1/account/export"))
                .POST(HttpRequest.BodyPublishers.noBody())
        val cookies = device.accessCookie + CSRF_COOKIE
        request.header("Cookie", cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" })
        CSRF_HEADER.forEach(request::header)
        return HttpClient.newHttpClient().send(request.build(), handler)
    }

    private fun JsonNode?.elements(): List<JsonNode> =
        when {
            this == null -> emptyList()
            isArray -> values().toList()
            else -> listOf(this)
        }

    /** Paths of all fields; every element of an array counts. */
    private fun fields(
        node: JsonNode,
        path: String = "",
    ): Set<String> =
        when {
            node.isObject -> node.properties().flatMap { (name, value) -> fields(value, "$path.$name") + "$path.$name" }.toSet()
            node.isArray -> node.values().flatMap { fields(it, "$path[]") }.toSet()
            else -> emptySet()
        }

    private companion object {
        /** Where the file shows the rows of each table. */
        val SECTIONS =
            mapOf(
                "users" to "account",
                "user_identities" to "identities",
                "user_roles" to "roles",
                "auth_sessions" to "devices",
                "auth_events" to "securityEvents",
                "corrections" to "corrections",
                "correction_mistakes" to "corrections.mistakes",
                "quiz_attempts" to "quizAttempts",
                "user_tag_stats" to "tagStats",
                "learning_activities" to "learningActivities",
                "usage_counters" to "dailyUsage",
                "usage_reservations" to "usageRequests",
            )

        /** Tables that are deleted with the account but deliberately left out, with the reason. */
        val EXCLUDED_TABLES =
            mapOf(
                "auth_refresh_tokens" to "Hashes of sign-in tokens. When a device was used is in its device record.",
            )
    }
}
