package io.github.dobbylee.cherryk.presentation.correction

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.LockObserver
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.auth.TIMEOUT
import io.github.dobbylee.cherryk.application.correction.CorrectionHistoryService
import io.github.dobbylee.cherryk.application.correction.CorrectionMistake
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistence
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistenceInput
import io.github.dobbylee.cherryk.application.correction.CorrectionResult
import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.learning.api.LearnerLock
import io.github.dobbylee.cherryk.support.csrf
import io.github.dobbylee.cherryk.support.signedIn
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension::class)
class CorrectionHistoryIntegrationTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val identities: OidcIdentityResolver,
    @Autowired private val corrections: CorrectionPersistence,
    @Autowired private val history: CorrectionHistoryService,
    @Autowired private val deletion: AccountDeletionService,
    @Autowired private val lock: LearnerLock,
    @Autowired private val mvc: MockMvc,
    @Autowired transactionManager: PlatformTransactionManager,
    @Autowired dataSource: HikariDataSource,
) : PostgreSqlIntegrationTest() {
    private val transactions = TransactionTemplate(transactionManager)
    private val locks = LockObserver(dataSource)
    private val executor = Executors.newFixedThreadPool(8)
    private val userIds = mutableListOf<Long>()
    private val mapper = jacksonObjectMapper()

    @AfterEach
    fun cleanup() {
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
        userIds.forEach { jdbc.sql("DELETE FROM users WHERE id = :id").param("id", it).update() }
    }

    @Test
    fun `the list shows own corrections newest first, and paging neither skips nor repeats`() {
        val id = user()
        val saved = List(5) { index -> correct(id, if (index == 0) FIRST else SECOND, DetailTag.PARTICLE_OBJECT, DetailTag.SPACING) }
        val other = correct(user(), SECOND)

        val pages = mutableListOf<List<String>>()
        var cursor: String? = null
        do {
            val body = body("/api/v1/corrections?limit=2" + cursor?.let { "&cursor=$it" }.orEmpty(), id)
            pages += body["items"].values().map { it["correctionId"].stringValue() }
            cursor = body["nextCursor"].takeUnless { it.isNull }?.stringValue()
        } while (cursor != null)

        assertEquals(listOf(2, 2, 1), pages.map { it.size })
        assertEquals((saved.drop(1).reversed() + saved.first()).map(Long::toString), pages.flatten())
        assertFalse(other.toString() in pages.flatten())
        val item = body("/api/v1/corrections?limit=1", id)["items"][0]
        assertEquals(listOf("particles", "spelling_spacing"), item["categories"].values().map { it.stringValue() })
        assertEquals(2, item["mistakeCount"].intValue())
    }

    @Test
    fun `a long text is cut in the list only`() {
        val id = user()
        val text = "가".repeat(119) + "😀" + "나"
        val correction = correct(id, FIRST, text = text)
        correct(id, SECOND, text = text.dropLast(1))

        val items = body("/api/v1/corrections", id)["items"]

        assertEquals(text.dropLast(1), items[0]["preview"].stringValue())
        assertEquals(text.dropLast(1) + "…", items[1]["preview"].stringValue())
        assertEquals(text, body("/api/v1/corrections/$correction", id)["originalText"].stringValue())
    }

    @Test
    fun `the detail has the whole correction and tolerates missing explanations`() {
        val id = user()
        val correction = correct(id, FIRST, DetailTag.PARTICLE_OBJECT, DetailTag.PARTICLE_TOPIC)
        jdbc.sql("UPDATE corrections SET explanation_en = NULL WHERE id = :id").param("id", correction).update()
        jdbc
            .sql("UPDATE correction_mistakes SET original_part = NULL, corrected_part = NULL, explanation_en = NULL WHERE correction_id = :id")
            .param("id", correction)
            .update()

        val body = body("/api/v1/corrections/$correction", id)

        assertTrue(body["explanationEn"].isNull)
        assertEquals(2, body["mistakes"].size())
        assertTrue(body["mistakes"][0]["originalPart"].isNull)
        assertEquals("particles", body["mistakes"][0]["category"].stringValue())
        assertEquals(FIRST, body["createdAt"].stringValue())
    }

    @Test
    fun `a missing correction, one of someone else, and an impossible id are answered the same`() {
        val id = user()
        val own = correct(id, FIRST)
        val foreign = correct(user(), FIRST)
        val login = signedIn(id)
        listOf(foreign.toString(), Long.MAX_VALUE.toString(), "0$own", "0", "-1", "abc", "99999999999999999999").forEach { value ->
            listOf(get("/api/v1/corrections/$value"), delete("/api/v1/corrections/$value").with(csrf())).forEach {
                mvc
                    .perform(it.with(login))
                    .andExpect(status().isNotFound)
                    .andExpect(jsonPath("$.error.code").value("correction_not_found"))
                    .andExpect(jsonPath("$.error.message").value("Correction was not found."))
            }
        }
        assertEquals(2, count("corrections WHERE id IN ($own, $foreign)"))
    }

    @Test
    fun `reading and deleting need a signed-in learner, and deleting a CSRF token`() {
        val id = user()
        val correction = correct(id, FIRST)
        listOf("/api/v1/corrections", "/api/v1/corrections/$correction").forEach {
            mvc.perform(get(it)).andExpect(status().isUnauthorized)
        }
        mvc.perform(delete("/api/v1/corrections/$correction").with(csrf())).andExpect(status().isUnauthorized)
        mvc.perform(delete("/api/v1/corrections/$correction").with(signedIn(id))).andExpect(status().isForbidden)
        listOf("limit=0", "limit=05", "limit=+5", "limit=51", "limit=x", "cursor=x").forEach {
            mvc.perform(get("/api/v1/corrections?$it").with(signedIn(id))).andExpect(status().isBadRequest)
        }
        assertEquals(1, count("corrections WHERE id = $correction"))
    }

    @Test
    fun `deleting removes the text, mistakes, and activity, counts tags again, and keeps the AI usage`() {
        val id = user()
        val kept = correct(id, FIRST, DetailTag.PARTICLE_OBJECT)
        val deleted = correct(id, SECOND, DetailTag.PARTICLE_OBJECT, DetailTag.PARTICLE_OBJECT, DetailTag.SPACING)
        jdbc
            .sql("INSERT INTO usage_counters (user_id, feature, usage_date, units) VALUES (:id, 'correction', DATE '2032-03-02', 2)")
            .param("id", id)
            .update()
        assertEquals(mapOf("particle_object" to 2, "spacing" to 1), stats(id))

        mvc
            .perform(delete("/api/v1/corrections/$deleted").with(signedIn(id)).with(csrf()))
            .andExpect(status().isNoContent)
            .andExpect(header().string("Cache-Control", "no-store"))

        assertEquals(listOf(kept.toString()), body("/api/v1/corrections", id)["items"].values().map { it["correctionId"].stringValue() })
        assertEquals(0, count("correction_mistakes WHERE correction_id = $deleted"))
        assertEquals(0, count("learning_activities WHERE correction_id = $deleted"))
        assertEquals(1, count("learning_activities WHERE user_id = $id"))
        assertEquals(mapOf("particle_object" to 1), stats(id))
        assertEquals(1, count("user_tag_stats WHERE user_id = $id AND last_seen_at = '$FIRST'"))
        assertEquals(1, count("usage_counters WHERE user_id = $id AND units = 2"))
        mvc
            .perform(delete("/api/v1/corrections/$deleted").with(signedIn(id)).with(csrf()))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `a failed recount keeps the correction and logs no text`(output: CapturedOutput) {
        val id = user()
        correct(id, FIRST, DetailTag.PARTICLE_OBJECT)
        val correction = correct(id, SECOND, DetailTag.PARTICLE_OBJECT)
        jdbc.sql("ALTER TABLE user_tag_stats ADD CONSTRAINT test_recount_failure CHECK (user_id <> $id OR count <> 1) NOT VALID").update()
        try {
            mvc
                .perform(delete("/api/v1/corrections/$correction").with(signedIn(id)).with(csrf()))
                .andExpect(status().isInternalServerError)
                .andExpect(jsonPath("$.error.code").value("server_error"))
        } finally {
            jdbc.sql("ALTER TABLE user_tag_stats DROP CONSTRAINT test_recount_failure").update()
        }
        assertEquals(1, count("corrections WHERE id = $correction"))
        assertEquals(mapOf("particle_object" to 2), stats(id))
        assertFalse("학습 문장" in output.all)
    }

    @Test
    fun `deleting waits for a correction that is being saved and counts it`() {
        val id = user()
        val correction = correct(id, FIRST, DetailTag.PARTICLE_OBJECT)

        val waiting =
            transactions.execute {
                lock.lock(id)
                correct(id, SECOND, DetailTag.PARTICLE_OBJECT)
                executor.submit(Callable { history.delete(id, correction) }).also { locks.awaitBlocked(1) }
            }

        assertTrue(waiting.get(TIMEOUT.seconds, TimeUnit.SECONDS))
        assertEquals(mapOf("particle_object" to 1), stats(id))
    }

    @Test
    fun `tag statistics equal the corrections left after saving and deleting at the same time`() {
        val id = user()
        val old = List(20) { correct(id, FIRST, DetailTag.PARTICLE_OBJECT, DetailTag.SPACING) }
        val work =
            old.flatMap { correction ->
                listOf<() -> Any?>(
                    { history.delete(id, correction) },
                    { history.delete(id, correction) },
                    { correct(id, SECOND, DetailTag.PARTICLE_OBJECT) },
                )
            }

        val results = executor.invokeAll(work.map { Callable { it() } }).map { it.get(TIMEOUT.seconds, TimeUnit.SECONDS) }

        assertEquals(20, results.count { it == true })
        assertEquals(20, results.count { it == false })
        assertEquals(mapOf("particle_object" to 20), stats(id))
        assertEquals(20, count("learning_activities WHERE user_id = $id"))
    }

    @Test
    fun `deleting for an account that was deleted meanwhile is answered as signed out`() {
        val id = user()
        val correction = correct(id, FIRST)
        deletion.delete(id)

        mvc
            .perform(delete("/api/v1/corrections/$correction").with(signedIn(id)).with(csrf()))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `no text of the learner reaches the log`(output: CapturedOutput) {
        val id = user()
        val correction = correct(id, FIRST, DetailTag.PARTICLE_OBJECT, text = "비밀 문장")
        body("/api/v1/corrections", id)
        body("/api/v1/corrections/$correction", id)
        mvc.perform(delete("/api/v1/corrections/$correction").with(signedIn(id)).with(csrf())).andExpect(status().isNoContent)

        assertFalse("비밀 문장" in output.all)
    }

    private fun body(
        path: String,
        userId: Long,
    ) = mapper.readTree(
        mvc
            .perform(get(path).with(signedIn(userId)))
            .andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn()
            .response
            .getContentAsString(Charsets.UTF_8),
    )

    private fun user(): Long {
        val subject = "history-${UUID.randomUUID()}"
        val profile = OidcIdentityProfile(GOOGLE_ISSUER, subject, "$subject@example.com", true, "History test", null)
        return identities.resolveOrCreate(profile).id.also { userIds.add(it) }
    }

    private fun correct(
        userId: Long,
        at: String,
        vararg tags: DetailTag,
        text: String = "학습 문장",
    ): Long =
        corrections
            .persist(
                CorrectionPersistenceInput(
                    userId,
                    CorrectionInputType.TEXT,
                    text,
                    CorrectionResult(
                        text,
                        "Explanation.",
                        tags.map { CorrectionMistake(it, null, "원문", "교정", "Why.", MistakeSeverity.MINOR) },
                    ),
                    Instant.parse(at),
                ),
            ).correctionId

    private fun stats(userId: Long): Map<String, Int> =
        jdbc
            .sql("SELECT tag, count FROM user_tag_stats WHERE user_id = :userId")
            .param("userId", userId)
            .query { row, _ -> row.getString("tag") to row.getInt("count") }
            .list()
            .toMap()

    private fun count(source: String): Int = jdbc.sql("SELECT count(*) FROM $source").query(Int::class.java).single()

    private companion object {
        const val FIRST = "2032-03-01T00:00:00Z"
        const val SECOND = "2032-03-02T00:00:00Z"
    }
}
