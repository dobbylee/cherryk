package io.github.dobbylee.cherryk.presentation.account

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.AuthSessionStore
import io.github.dobbylee.cherryk.application.auth.LockObserver
import io.github.dobbylee.cherryk.application.auth.PausePoint
import io.github.dobbylee.cherryk.application.auth.TIMEOUT
import io.github.dobbylee.cherryk.application.auth.afterEach
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.ocr.OcrProviderException
import io.github.dobbylee.cherryk.support.FullAccount
import io.github.dobbylee.cherryk.support.LostCommit
import io.github.dobbylee.cherryk.support.Reply
import io.github.dobbylee.cherryk.support.RequestHooks
import io.github.dobbylee.cherryk.support.RequestHooksConfiguration
import io.github.dobbylee.cherryk.support.SignedInDevice
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import io.github.dobbylee.cherryk.support.UserOwnedTables
import io.github.dobbylee.cherryk.support.contentsOf
import io.github.dobbylee.cherryk.support.deleteFullAccounts
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.PlatformTransactionManager
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.http.HttpRequest
import java.sql.DriverManager
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@Import(RequestHooksConfiguration::class)
@ExtendWith(OutputCaptureExtension::class)
class AccountDeletionEndpointIntegrationTest(
    @Autowired private val deletion: AccountDeletionService,
    @Autowired private val store: AuthSessionStore,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val hooks: RequestHooks,
    @Autowired dataSource: DataSource,
) : TokenAuthIntegrationTest() {
    private val pool = (dataSource as DelegatingDataSource).targetDataSource as HikariDataSource
    private val locks = LockObserver(pool)
    private val pause = PausePoint()
    private val executor = Executors.newCachedThreadPool()

    @BeforeEach
    fun resetHooks() = hooks.reset()

    @AfterEach
    fun cleanUp() {
        jdbcClient.deleteFullAccounts()
        pause.release()
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
    }

    @Test
    fun `deleting an account removes its rows from every table and changes no other row`() {
        // The learning content and the service-wide counters do not belong to an account.
        val tables =
            UserOwnedTables.read(jdbcClient, emptyMap()).tables +
                setOf("spring_session", "spring_session_attributes")
        val bystander = FullAccount(jdbcClient, createUser()).fill().addOldSession()
        val before = jdbcClient.contentsOf(tables)
        val account = FullAccount(jdbcClient, createUser()).fill()
        val device = signIn(account.userId)
        account.addOldSession()
        val filled = jdbcClient.contentsOf(tables)
        tables.forEach { assertNotEquals(before[it], filled[it], "$it holds nothing of the account") }

        val reply = delete(device)

        assertEquals(204, reply.status)
        assertEquals("", reply.body)
        assertEquals(listOf("", ""), listOf("CHERRYK_ACCESS", "CHERRYK_REFRESH").map(reply::cookie))
        val after = jdbcClient.contentsOf(tables)
        tables.forEach { assertEquals(before[it], after[it], it) }

        assertSignedOut(device)
        assertEquals(401, delete(device).status)
        assertTrue(deletion.delete(bystander.userId))
    }

    @Test
    fun `only the exact confirmation deletes`() {
        val device = signIn()
        val invalid = fixtures["invalidAccountDeletionRequests"].values().map { it.toString() }
        assertTrue(invalid.isNotEmpty())

        (invalid + listOf("[]", "\"DELETE\"", "{", "")).forEach { body ->
            val reply = delete(device, body)
            assertEquals(400, reply.status, body)
            assertTrue(reply.body.startsWith("""{"error":{"code":"invalid_request","""), body)
            assertEquals(emptyList(), reply.setCookies, body)
        }
        val asText = mapOf("Content-Type" to "text/plain")
        val confirmed = body(confirmationFor(device.session.userId))
        assertEquals(400, send("POST", DELETION, device.accessCookie + CSRF_COOKIE, CSRF_HEADER + asText, confirmed).status)
        assertEquals(403, send("POST", DELETION, device.accessCookie, JSON, confirmed).status)
        assertEquals(401, send("POST", DELETION, CSRF_COOKIE, CSRF_HEADER + JSON, confirmed).status)
        assertEquals(1, users(device))

        assertEquals(204, delete(device).status)
    }

    @Test
    fun `a screen that shows another account than the signed-in one deletes neither`() {
        val shown = signIn()
        // Another tab signed in with this account and replaced the cookies.
        val signedIn = signIn()

        // Whether the other account exists makes no difference.
        listOf("${shown.session.userId}", "${Long.MAX_VALUE}", "9".repeat(30)).forEach { userId ->
            val reply = delete(signedIn, confirmationFor(userId))
            assertEquals(409, reply.status, userId)
            assertEquals(fixtures["accountChangedError"], jacksonObjectMapper().readTree(reply.body), userId)
            assertEquals(emptyList(), reply.setCookies, userId)
        }

        assertEquals(listOf(1, 1), listOf(shown, signedIn).map(::users))
        assertEquals(204, delete(signedIn).status)
        assertEquals(listOf(1, 0), listOf(shown, signedIn).map(::users))
    }

    @Test
    fun `someone under 14 can delete the account and no reason is kept`(output: CapturedOutput) {
        val userId = createUser(ageConfirmed = false)
        val device = signIn(userId)

        assertEquals(204, delete(device, """{"confirmation":"DELETE","userId":"$userId","reason":"under_14"}""").status)

        assertEquals(0, users(device))
        assertEquals(emptyList(), events(userId))
        listOf("under_14", "token-$userId").forEach { assertFalse(output.all.contains(it), it) }
    }

    @Test
    fun `a lost commit says neither that the account is deleted nor that it still exists`() {
        LostCommit.entries.forEach { lost ->
            val device = signIn()
            faults.lostCommit = lost
            val reply = delete(device)
            faults.clear()

            assertEquals(500, reply.status)
            assertEquals("""{"error":{"code":"server_error","message":"Authentication is unavailable."}}""", reply.body)
            assertEquals(emptyList(), reply.setCookies)
            // The next attempt settles it.
            assertEquals(if (lost == LostCommit.STORED) 401 else 204, delete(device).status)
            assertEquals(0, users(device))
        }
    }

    @Test
    fun `a failure before the deletion is a 503 and keeps the account`() {
        val device = signIn()
        faults.onBegin = CannotCreateTransactionException("simulated")
        val reply = delete(device)
        faults.clear()

        assertEquals(503, reply.status)
        assertEquals(emptyList(), reply.setCookies)
        assertEquals(1, users(device))
    }

    @Test
    fun `the second of two simultaneous deletions is a 401`() {
        val device = signIn()
        val first = pausedDeletion(device)
        val second = async { delete(device) }
        locks.awaitBlocked(1)
        pause.release()

        assertTrue(first.result())
        assertUnauthorized(second.result())
    }

    @Test
    fun `a correction whose account is deleted during the provider call or after it was stored is a 401`(output: CapturedOutput) {
        val moments =
            mapOf<String, (SignedInDevice) -> Unit>(
                "before it is stored" to { hooks.duringProviderCall = { deleteAccountOf(it) } },
                "after it was stored" to { hooks.afterCorrectionIsStored = { deleteAccountOf(it) } },
                "before the provider fails" to {
                    hooks.duringProviderCall = {
                        deleteAccountOf(it)
                        throw CorrectionProviderException("timeout", RequestHooks.ORIGINAL_TEXT)
                    }
                },
            )
        moments.forEach { (moment, prepare) ->
            hooks.reset()
            val device = signIn()
            prepare(device)

            assertUnauthorized(correct(device), moment)

            assertEquals(1, hooks.providerCalls.get(), moment)
            assertEquals(0, corrections(device), moment)
            assertNothingIsSentAgain(device, ::correct)
        }
        assertEquals(emptyList(), reportedErrors())
        listOf(RequestHooks.ORIGINAL_TEXT, RequestHooks.CORRECTED_TEXT).forEach { assertFalse(output.all.contains(it)) }
    }

    @Test
    fun `a photo whose account is deleted during the provider call is a 401 without the text`(output: CapturedOutput) {
        listOf(null, "empty_result", "timeout").forEach { failure ->
            hooks.reset()
            val device = signIn()
            hooks.duringProviderCall = {
                deleteAccountOf(device)
                failure?.let { throw OcrProviderException(it, RequestHooks.EXTRACTED_TEXT) }
            }

            assertUnauthorized(extract(device), "$failure")

            assertEquals(1, hooks.providerCalls.get())
            assertNothingIsSentAgain(device, ::extract)
        }
        assertEquals(emptyList(), reportedErrors())
        assertFalse(output.all.contains(RequestHooks.EXTRACTED_TEXT))
    }

    @Test
    fun `requests that wait for a deletion are a 401 and never reach a provider`() {
        val (quizId, choiceId) = approveQuiz()
        val device = signIn()
        val requests =
            listOf<() -> Reply>(
                { correct(device) },
                { extract(device) },
                { post(device, "/api/v1/quizzes/attempt", """{"quizId":"$quizId","selectedChoiceId":"$choiceId"}""") },
            )
        val deleted = pausedDeletion(device)
        val replies = requests.map { request -> async(request) }
        locks.awaitBlocked(requests.size)
        pause.release()

        assertTrue(deleted.result())
        replies.forEach { assertUnauthorized(it.result()) }
        // Other tests expect no approved quizzes but their own.
        jdbcClient.sql("UPDATE quiz_questions SET status = 'retired' WHERE id::text = :quizId").param("quizId", quizId).update()
        assertEquals(0, hooks.providerCalls.get())
        assertEquals(emptyList(), reportedErrors())
    }

    @Test
    fun `a usage reservation that loses a deadlock to a deletion is a 401 without a provider call`() {
        val device = signIn()
        val (correction, deletionResult) = correctionLosingADeadlockTo(device) {}

        assertTrue(deletionResult.getOrThrow())
        assertUnauthorized(correction)
        assertEquals(0, hooks.providerCalls.get())
        assertEquals(0, usage(device, "usage_counters"))
        assertEquals(emptyList(), reportedErrors())
    }

    @Test
    fun `a usage reservation that loses a deadlock runs again when the account stays`() {
        val device = signIn()
        val (correction, deletionResult) =
            correctionLosingADeadlockTo(device) { throw IllegalStateException("The deletion fails after all.") }

        assertFailsWith<IllegalStateException> { deletionResult.getOrThrow() }
        assertEquals(200, correction.status, correction.body)
        assertEquals(1, hooks.providerCalls.get())
        // One from before the deadlock and exactly one from the request that was repeated.
        assertEquals(2, usage(device, "usage_counters"))
        assertEquals(2, usage(device, "usage_reservations"))
        assertEquals(2, corrections(device))
    }

    /**
     * Holds the service-wide counter so that the reservation stops while it owns the
     * counter of the user. The deletion then locks the user and waits for that counter, and
     * once the reservation continues to the user row, both wait for each other. Only the
     * reservation checks for a deadlock before the test ends, so PostgreSQL aborts it.
     */
    private fun correctionLosingADeadlockTo(
        device: SignedInDevice,
        afterDelete: () -> Unit,
    ): Pair<Reply, Result<Boolean>> {
        assertEquals(200, correct(device).status, "creates both counters")
        hooks.reset()
        val attempts = AtomicInteger()
        val slowToNotice =
            store.afterEach { name ->
                if (name == AuthSessionStore::lockUser.name) {
                    attempts.incrementAndGet()
                    jdbcClient.sql("SET LOCAL deadlock_timeout = '1h'").update()
                }
                if (name == AuthSessionStore::deleteUser.name) {
                    afterDelete()
                }
            }
        return DriverManager.getConnection(pool.jdbcUrl, pool.username, pool.password).use { connection ->
            connection.autoCommit = false
            connection.createStatement().execute("SELECT 1 FROM global_usage_counters WHERE feature = 'correction' FOR UPDATE")
            val correction = async { correct(device) }
            locks.awaitBlocked(1)
            val deletionResult =
                async {
                    runCatching {
                        AccountDeletionService(slowToNotice, transactionManager).delete(device.session.userId)
                    }
                }
            locks.awaitBlocked(2)
            connection.rollback()

            (correction.result() to deletionResult.result()).also {
                assertEquals(1, attempts.get(), "the deletion must not have been the victim")
            }
        }
    }

    /** Returns the ids of the quiz and one of its choices. */
    private fun approveQuiz(): Pair<String, String> {
        val account = FullAccount(jdbcClient, createUser()).fill()
        return jdbcClient
            .sql(
                """
                UPDATE quiz_questions quiz SET status = 'approved'
                FROM quiz_attempts attempt
                WHERE quiz.id = attempt.quiz_question_id AND attempt.user_id = :userId AND attempt.is_correct
                RETURNING quiz.id, attempt.selected_choice_id
                """.trimIndent(),
            ).param("userId", account.userId)
            .query { row, _ -> row.getString(1) to row.getString(2) }
            .single()
    }

    private fun pausedDeletion(device: SignedInDevice): Future<Boolean> {
        val paused = AccountDeletionService(pause.after(store, AuthSessionStore::lockUser), transactionManager)
        return async { paused.delete(device.session.userId) }.also { pause.awaitReached() }
    }

    /** The web client refreshes after a 401 and sends the request again only if that succeeds. */
    private fun assertNothingIsSentAgain(
        device: SignedInDevice,
        request: (SignedInDevice) -> Reply,
    ) {
        assertSignedOut(device)
        assertUnauthorized(request(device))
        assertEquals(1, hooks.providerCalls.get())
    }

    private fun assertSignedOut(device: SignedInDevice) {
        val refresh = post("/api/auth/refresh", device.refreshCookie)
        assertUnauthorized(refresh)
        assertEquals(listOf("", ""), listOf("CHERRYK_ACCESS", "CHERRYK_REFRESH").map(refresh::cookie))
    }

    private fun assertUnauthorized(
        reply: Reply,
        message: String? = null,
    ) {
        assertEquals("""401 {"error":{"code":"unauthorized","message":"Authentication required."}}""", "${reply.status} ${reply.body}", message)
    }

    private fun deleteAccountOf(device: SignedInDevice) = assertTrue(deletion.delete(device.session.userId))

    private fun users(device: SignedInDevice) = count("SELECT count(*) FROM users WHERE id = :id", device.session.userId)

    private fun corrections(device: SignedInDevice) =
        count("SELECT count(*) FROM corrections WHERE user_id = :id", device.session.userId)

    private fun usage(
        device: SignedInDevice,
        table: String,
    ) = count("SELECT coalesce(sum(units), 0) FROM $table WHERE user_id = :id", device.session.userId)

    private fun delete(
        device: SignedInDevice,
        body: String = confirmationFor(device.session.userId),
    ) = post(device, DELETION, body)

    private fun confirmationFor(userId: Any) = """{"confirmation":"DELETE","userId":"$userId"}"""

    private fun correct(device: SignedInDevice) =
        post(
            device,
            "/api/v1/corrections",
            """{"text":"${RequestHooks.ORIGINAL_TEXT}","inputType":"text","level":"beginner","correctionStyle":"minimal"}""",
        )

    private fun post(
        device: SignedInDevice,
        path: String,
        body: String,
    ) = send("POST", path, device.accessCookie + CSRF_COOKIE, CSRF_HEADER + JSON, body(body))

    private fun extract(device: SignedInDevice): Reply {
        val image = ByteArrayOutputStream().also { check(ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", it)) }
        val upload =
            "--x\r\nContent-Disposition: form-data; name=\"image\"; filename=\"a.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray() +
                image.toByteArray() + "\r\n--x--\r\n".toByteArray()
        return send(
            "POST",
            "/api/v1/ocr/extract",
            device.accessCookie + CSRF_COOKIE,
            CSRF_HEADER + mapOf("Content-Type" to "multipart/form-data; boundary=x"),
            HttpRequest.BodyPublishers.ofByteArray(upload),
        )
    }

    private fun body(text: String) = HttpRequest.BodyPublishers.ofString(text)

    private fun <T> async(block: () -> T): Future<T> = executor.submit<T> { block() }

    private fun <T> Future<T>.result(): T = get(TIMEOUT.seconds, TimeUnit.SECONDS)

    private companion object {
        const val DELETION = "/api/v1/account/deletion"
        val fixtures: JsonNode = ClassPathResource("account-deletion.json").inputStream.use(jacksonObjectMapper()::readTree)
        val JSON = mapOf("Content-Type" to "application/json")
    }
}
