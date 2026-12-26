package io.github.dobbylee.cherryk.learning

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.categoryOf
import io.github.dobbylee.cherryk.domain.grammar.storedCategorySql
import io.github.dobbylee.cherryk.learning.application.ActiveDay
import io.github.dobbylee.cherryk.learning.application.LearningProgressHistory
import io.github.dobbylee.cherryk.learning.application.LearningProgressService
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import io.github.dobbylee.cherryk.learning.domain.SkillState
import io.github.dobbylee.cherryk.support.signedIn
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals

@SpringBootTest
@AutoConfigureMockMvc
class LearningProgressIntegrationTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val identities: OidcIdentityResolver,
    @Autowired private val history: LearningProgressHistory,
    @Autowired private val service: LearningProgressService,
    @Autowired private val mvc: MockMvc,
) : PostgreSqlIntegrationTest() {
    private val userIds = mutableListOf<Long>()
    private val quizIds = mutableListOf<Long>()

    @AfterEach
    fun cleanup() {
        userIds.forEach { jdbc.sql("DELETE FROM users WHERE id = :id").param("id", it).update() }
        quizIds.forEach { jdbc.sql("DELETE FROM quiz_questions WHERE id = :id").param("id", it).update() }
    }

    @Test
    fun `a learner without records has every category without data`() {
        assertEquals(LearningCategory.entries.map { LearningSkill(it) }, service.skills(learner()))
    }

    @Test
    fun `only the last answer to a quiz counts and a repeated one adds nothing`() {
        val id = learner()
        val quiz = quiz()
        answer(id, quiz, true, "2032-03-01T00:00:00Z")
        answer(id, quiz, true, "2032-03-02T00:00:00Z")
        answer(id, quiz, false, "2032-03-03T00:00:00Z")
        answer(learner(), quiz(), true, "2032-03-03T00:00:00Z")

        assertEquals(LearningSkill(PARTICLES, 1, 0, 0, Instant.parse("2032-03-03T00:00:00Z")), skill(id))
        // The later row wins when two answers have the same time.
        answer(id, quiz, true, "2032-03-03T00:00:00Z")
        assertEquals(1, skill(id).correctCount)
    }

    @Test
    fun `a correction counts once for each category it has mistakes of`() {
        val id = learner()
        correct(id, "2032-03-01T00:00:00Z", GrammarTag.PARTICLE_OBJECT, GrammarTag.PARTICLE_TOPIC, GrammarTag.SPACING)
        correct(id, "2032-03-02T00:00:00Z")
        correct(learner(), "2032-03-02T00:00:00Z", GrammarTag.PARTICLE_OBJECT)

        val at = Instant.parse("2032-03-01T00:00:00Z")
        assertEquals(LearningSkill(PARTICLES, 1, 0, 1, at), skill(id))
        assertEquals(LearningSkill(LearningCategory.SPELLING_SPACING, 1, 0, 1, at), skill(id, LearningCategory.SPELLING_SPACING))
        assertEquals(0, skill(id, LearningCategory.WORD_CHOICE).evidenceCount)
    }

    @Test
    fun `only the latest ten results decide but all corrections are counted`() {
        val id = learner()
        repeat(5) { correct(id, "2032-03-0${it + 1}T00:00:00Z", GrammarTag.PARTICLE_OBJECT) }
        repeat(8) { answer(id, quiz(), true, "2032-04-0${it + 1}T00:00:00Z") }

        val skill = skill(id)

        assertEquals(LearningSkill(PARTICLES, 10, 8, 5, Instant.parse("2032-04-08T00:00:00Z")), skill)
        assertEquals(SkillState.STRONG, skill.state)
    }

    @Test
    fun `rows without a stored category get the one of their tag, for every tag`() {
        val id = learner()
        GrammarTag.entries.forEach { tag ->
            val found =
                jdbc
                    .sql("SELECT ${storedCategorySql("r")} FROM (VALUES (CAST(NULL AS text), :tag)) r (category_code, tag)")
                    .param("tag", tag.databaseValue)
                    .query(String::class.java)
                    .single()
            assertEquals(categoryOf(null, tag).databaseValue, found)
        }
        correct(id, "2032-03-01T00:00:00Z", GrammarTag.HONORIFIC, category = null)
        answer(id, quiz(category = null), true, "2032-03-02T00:00:00Z")

        assertEquals(1, skill(id, LearningCategory.POLITENESS_STYLE).evidenceCount)
        assertEquals(1, skill(id).correctCount)
        // A stored detail tag can put a row into another category than its tag would.
        val moved = learner()
        correct(moved, "2032-03-01T00:00:00Z", GrammarTag.MISSING_WORD, category = DetailTag.PARTICLE_OBJECT.category)
        assertEquals(1, skill(moved).evidenceCount)
        assertEquals(0, skill(moved, LearningCategory.WORD_CHOICE).evidenceCount)
    }

    @Test
    fun `the calendar counts each local date once with its activities, up to today`() {
        val id = learner("America/Los_Angeles")
        // Saved in Seoul before a move: the 10th is still to come in Los Angeles.
        activity(id, "2032-03-09T16:00:00Z", "2032-03-10")
        activity(id, "2032-03-08T16:00:00Z", "2032-03-09")
        activity(id, "2032-03-09T15:00:00Z", "2032-03-09")
        activity(id, "2032-03-08T20:00:00Z", null)
        activity(id, "2032-03-09T20:00:00Z", null)
        activity(id, "2029-02-28T12:00:00Z", "2029-02-28")
        activity(learner(), "2032-03-09T15:00:00Z", "2032-03-07")

        val calendar = calendarAt(id, "2032-03-09T17:00:00Z")

        assertEquals("America/Los_Angeles", calendar.timeZone)
        assertEquals("2032-03-09", calendar.today.toString())
        assertEquals("2029-02-28", calendar.from.toString())
        assertEquals(
            listOf(day("2029-02-28", 1), day("2032-03-08", 1), day("2032-03-09", 2)),
            calendar.activeDays,
        )
        assertEquals(day("2032-03-10", 1), calendarAt(id, "2032-03-10T17:00:00Z").activeDays.last())
    }

    @Test
    fun `an empty calendar starts today, also without a time zone`() {
        val calendar = calendarAt(user(), "2032-03-09T17:00:00Z")

        assertEquals("UTC", calendar.timeZone)
        assertEquals(emptyList(), calendar.activeDays)
        assertEquals("2032-03-09", calendar.today.toString())
        assertEquals(calendar.today, calendar.from)
    }

    @Test
    fun `endpoints need a signed-in learner and are never cached`() {
        val id = learner()
        correct(id, "2026-03-01T00:00:00Z", GrammarTag.PARTICLE_OBJECT)
        val login = signedIn(id)
        listOf("skills", "calendar").forEach { path ->
            mvc.perform(get("/api/v1/learning/$path")).andExpect(status().isUnauthorized)
            mvc
                .perform(get("/api/v1/learning/$path").with(login))
                .andExpect(status().isOk)
                .andExpect(header().string("Cache-Control", "no-store"))
        }
    }

    private fun skill(
        userId: Long,
        category: LearningCategory = PARTICLES,
    ) = service.skills(userId).single { it.category == category }

    private fun calendarAt(
        userId: Long,
        now: String,
    ) = LearningProgressService(history, Clock.fixed(Instant.parse(now), ZoneOffset.UTC)).activityCalendar(userId)

    private fun day(
        date: String,
        count: Int,
    ) = ActiveDay(LocalDate.parse(date), count)

    private fun user(): Long {
        val subject = "progress-${UUID.randomUUID()}"
        val profile = OidcIdentityProfile(GOOGLE_ISSUER, subject, "$subject@example.com", true, "Progress test", null)
        return identities.resolveOrCreate(profile).id.also { userIds.add(it) }
    }

    private fun learner(timeZone: String = "Asia/Seoul"): Long =
        user().also {
            jdbc.sql("UPDATE users SET time_zone = :zone WHERE id = :id").param("zone", timeZone).param("id", it).update()
        }

    private fun correct(
        userId: Long,
        at: String,
        vararg tags: GrammarTag,
        category: LearningCategory? = tags.firstOrNull()?.let { categoryOf(null, it) },
    ): Long {
        val correction =
            jdbc
                .sql(
                    """
                    INSERT INTO corrections (user_id, input_type, original_text, corrected_text, created_at)
                    VALUES (:userId, 'text', '원문', '교정', CAST(:at AS timestamptz)) RETURNING id
                    """.trimIndent(),
                ).param("userId", userId)
                .param("at", at)
                .query(Long::class.java)
                .single()
        tags.forEachIndexed { index, tag ->
            jdbc
                .sql(
                    """
                    INSERT INTO correction_mistakes (correction_id, tag, category_code, created_at)
                    VALUES (:correction, :tag, :category, CAST(:at AS timestamptz))
                    """.trimIndent(),
                ).param("correction", correction)
                .param("tag", tag.databaseValue)
                .param("category", (if (index == 0) category else categoryOf(null, tag))?.databaseValue)
                .param("at", at)
                .update()
        }
        return correction
    }

    private fun activity(
        userId: Long,
        at: String,
        localDate: String?,
    ) = jdbc
        .sql(
            """
            INSERT INTO learning_activities (user_id, correction_id, occurred_at, local_date, time_zone)
            VALUES (:userId, :correction, CAST(:at AS timestamptz), CAST(:date AS date), :zone)
            """.trimIndent(),
        ).param("userId", userId)
        .param("correction", correct(userId, at))
        .param("at", at)
        .param("date", localDate)
        .param("zone", localDate?.let { "Asia/Seoul" })
        .update()

    private fun quiz(category: LearningCategory? = PARTICLES): Long {
        val id =
            jdbc
                .sql(
                    """
                    INSERT INTO quiz_questions (
                        tag, category_code, difficulty, content_fingerprint, status, question_en, sentence_ko,
                        answer_explanation_en
                    ) VALUES (
                        'particle_object', :category, 'beginner', :fingerprint, 'approved', 'Choose.', '문장', 'Explanation.'
                    ) RETURNING id
                    """.trimIndent(),
                ).param("category", category?.databaseValue)
                .param("fingerprint", UUID.randomUUID().toString())
                .query(Long::class.java)
                .single()
        quizIds.add(id)
        jdbc
            .sql(
                """
                INSERT INTO quiz_choices (quiz_question_id, choice_text, is_correct, sort_order)
                SELECT :id, 'choice ' || i, i = 0, i FROM generate_series(0, 3) i
                """.trimIndent(),
            ).param("id", id)
            .update()
        return id
    }

    private fun answer(
        userId: Long,
        quizId: Long,
        correct: Boolean,
        at: String,
    ) = jdbc
        .sql(
            """
            INSERT INTO quiz_attempts (user_id, quiz_question_id, selected_choice_id, is_correct, created_at)
            SELECT :userId, :quiz, id, is_correct, CAST(:at AS timestamptz)
            FROM quiz_choices
            WHERE quiz_question_id = :quiz AND sort_order = :choice
            """.trimIndent(),
        ).param("userId", userId)
        .param("quiz", quizId)
        .param("choice", if (correct) 0 else 1)
        .param("at", at)
        .update()

    private companion object {
        val PARTICLES = LearningCategory.PARTICLES
    }
}
