package io.github.dobbylee.cherryk.learning

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.account.AccountProfileService
import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.LockObserver
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.auth.TIMEOUT
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistence
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistenceInput
import io.github.dobbylee.cherryk.application.correction.CorrectionResult
import io.github.dobbylee.cherryk.application.quiz.QuizAttemptInput
import io.github.dobbylee.cherryk.application.quiz.QuizAttemptResult
import io.github.dobbylee.cherryk.application.quiz.QuizAttemptService
import io.github.dobbylee.cherryk.application.quiz.QuizAttemptStore
import io.github.dobbylee.cherryk.application.quiz.QuizCommandService
import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizContent
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.learning.api.LearnerLock
import io.github.dobbylee.cherryk.learning.api.LearnerMissingException
import io.github.dobbylee.cherryk.learning.api.LearningActivityRecorder
import io.github.dobbylee.cherryk.learning.application.InvalidLearningTimeZone
import io.github.dobbylee.cherryk.learning.application.LearningActivityHistory
import io.github.dobbylee.cherryk.learning.application.LearningRhythmService
import io.github.dobbylee.cherryk.support.MutableClock
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest
class LearningDayIntegrationTest(
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val identities: OidcIdentityResolver,
    @Autowired private val profiles: AccountProfileService,
    @Autowired private val corrections: CorrectionPersistence,
    @Autowired private val attemptStore: QuizAttemptStore,
    @Autowired private val commands: QuizCommandService,
    @Autowired private val lock: LearnerLock,
    @Autowired private val recorder: LearningActivityRecorder,
    @Autowired private val history: LearningActivityHistory,
    @Autowired private val deletion: AccountDeletionService,
    @Autowired transactionManager: PlatformTransactionManager,
    @Autowired dataSource: HikariDataSource,
) : PostgreSqlIntegrationTest() {
    private val transactions = TransactionTemplate(transactionManager)
    private val clock = MutableClock(Instant.parse("2032-03-10T03:00:00Z"))
    private val attempts =
        QuizAttemptService(attemptStore, clock, lock, recorder).let { service ->
            // The service is created here, so its own @Transactional does not apply.
            { input: QuizAttemptInput -> transactions.execute { service.submit(input) } }
        }
    private val locks = LockObserver(dataSource)
    private val executor = Executors.newCachedThreadPool()
    private val userIds = mutableListOf<Long>()
    private val quizIds = mutableListOf<Long>()

    @AfterEach
    fun cleanup() {
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
        userIds.forEach { jdbc.sql("DELETE FROM users WHERE id = :id").param("id", it).update() }
        quizIds.forEach { jdbc.sql("DELETE FROM quiz_questions WHERE id = :id").param("id", it).update() }
    }

    @Test
    fun `an activity keeps the date and time zone it had when the time zone changes, even twice`() {
        val id = learner("Asia/Seoul")
        correct(id, "2032-03-08T16:00:00Z")
        assertEquals(listOf("2032-03-09" to "Asia/Seoul"), days(id))

        profiles.update(id, null, "America/New_York")
        correct(id, "2032-03-09T16:00:00Z")
        profiles.update(id, null, "Pacific/Auckland")
        correct(id, "2032-03-09T17:00:00Z")

        assertEquals(
            listOf(
                "2032-03-09" to "Asia/Seoul",
                "2032-03-09" to "America/New_York",
                "2032-03-10" to "Pacific/Auckland",
            ),
            days(id),
        )
        assertEquals(0, wrongDates(id))
    }

    @Test
    fun `activity without a date keeps the one it had in the previous time zone`() {
        val id = learner("Asia/Seoul")
        fromPreviousImage(id, "2032-03-08T16:00:00Z")
        fromPreviousImage(id, "2032-03-09T14:59:00Z")
        val other = learner("Asia/Seoul")
        fromPreviousImage(other, "2032-03-08T16:00:00Z")
        val before = rhythmDates(id, "UTC", "2032-03-10T03:00:00Z")
        assertEquals(setOf("2032-03-09"), before)

        profiles.update(id, null, "America/Los_Angeles")

        assertEquals(List(2) { "2032-03-09" to "Asia/Seoul" }, days(id))
        assertEquals(before, rhythmDates(id, "UTC", "2032-03-10T12:00:00Z"))
        assertEquals(listOf(null to null), days(other))
    }

    @Test
    fun `the first time zone gives earlier activity its date`() {
        val id = user()
        fromPreviousImage(id, "2032-03-08T16:00:00Z")

        profiles.completeOnboarding(id, UserLevel.BEGINNER, "Asia/Kathmandu")

        assertEquals(listOf("2032-03-08" to "Asia/Kathmandu"), days(id))
    }

    @Test
    fun `a level change alone does not date anything`() {
        val id = learner("Asia/Seoul")
        fromPreviousImage(id, "2032-03-08T16:00:00Z")

        profiles.update(id, UserLevel.INTERMEDIATE, null)

        assertEquals(listOf(null to null), days(id))
    }

    @Test
    fun `an account without a time zone is still counted in the requested one`() {
        val id = user()
        correct(id, "2032-03-08T16:00:00Z")
        assertEquals(listOf(null to null), days(id))

        assertEquals(setOf("2032-03-09"), rhythmDates(id, "Asia/Seoul", "2032-03-10T03:00:00Z"))
        assertEquals(setOf("2032-03-08"), rhythmDates(id, "America/New_York", "2032-03-10T03:00:00Z"))
    }

    @Test
    fun `the time zone of the account replaces the requested one, which must still be valid`() {
        val id = learner("Asia/Seoul")
        correct(id, "2032-03-09T16:00:00Z")
        val service = LearningRhythmService(history, Clock.fixed(Instant.parse("2032-03-09T16:30:00Z"), ZoneOffset.UTC))

        val rhythm = service.read(id, "America/New_York")

        assertEquals("Asia/Seoul", rhythm.timeZone)
        assertEquals("2032-03-10", rhythm.today.toString())
        assertEquals(1, rhythm.currentStreak)
        assertTrue(rhythm.days.last().active)
        assertFailsWith<InvalidLearningTimeZone> { service.read(id, "Mars/Olympus") }
    }

    @Test
    fun `a streak survives a move to the west and later activity continues it`() {
        val id = learner("Asia/Seoul")
        correct(id, "2032-03-08T03:00:00Z")
        correct(id, "2032-03-09T03:00:00Z")
        profiles.update(id, null, "America/Los_Angeles")

        fun streak(now: String) =
            LearningRhythmService(history, Clock.fixed(Instant.parse(now), ZoneOffset.UTC)).read(id, "UTC").currentStreak
        // Still the 8th there. The 9th is already saved but counts only once it has come.
        assertEquals(1, streak("2032-03-09T04:00:00Z"))
        assertEquals(2, streak("2032-03-09T20:00:00Z"))
        correct(id, "2032-03-10T20:00:00Z")
        assertEquals(3, streak("2032-03-10T21:00:00Z"))
    }

    @Test
    fun `daylight saving changes and fractional offsets give the actual local date`() {
        val newYork = learner("America/New_York")
        // The clock moves forward on 2032-03-14 at 07:00 UTC, so that day has 23 hours.
        listOf("2032-03-14T04:59:00Z", "2032-03-14T05:00:00Z", "2032-03-15T03:59:00Z", "2032-03-15T04:00:00Z")
            .forEach { correct(newYork, it) }
        assertEquals(
            listOf("2032-03-13", "2032-03-14", "2032-03-14", "2032-03-15"),
            days(newYork).map { it.first },
        )
        val kolkata = learner("Asia/Kolkata")
        listOf("2032-03-09T18:29:00Z", "2032-03-09T18:30:00Z").forEach { correct(kolkata, it) }
        assertEquals(listOf("2032-03-09", "2032-03-10"), days(kolkata).map { it.first })
    }

    @Test
    fun `an activity that waited for a time zone change uses the new one`() {
        val id = learner("Asia/Seoul")

        val waiting =
            transactions.execute {
                lock.lock(id)
                jdbc.sql("UPDATE users SET time_zone = 'America/New_York' WHERE id = :id").param("id", id).update()
                executor.submit { correct(id, "2032-03-09T16:00:00Z") }.also { locks.awaitBlocked(1) }
            }
        waiting.get(TIMEOUT.seconds, TimeUnit.SECONDS)

        assertEquals(listOf("2032-03-09" to "America/New_York"), days(id))
    }

    @Test
    fun `a time zone change waits for an activity that is being saved without a date`() {
        val id = learner("Asia/Seoul")

        val change =
            transactions.execute {
                lock.lock(id)
                fromPreviousImage(id, "2032-03-08T16:00:00Z")
                executor.submit { profiles.update(id, null, "America/New_York") }.also { locks.awaitBlocked(1) }
            }
        change.get(TIMEOUT.seconds, TimeUnit.SECONDS)

        assertEquals(listOf("2032-03-09" to "Asia/Seoul"), days(id))
    }

    @Test
    fun `an answer that waited for the learner gets the later time`() {
        val id = learner("Asia/Seoul")
        val (quiz, choice) = quiz()

        val waiting =
            transactions.execute {
                lock.lock(id)
                executor
                    .submit(Callable { attempts(QuizAttemptInput(id, quiz, choice)) })
                    .also { locks.awaitBlocked(1) }
                    .also { clock.advance(Duration.ofMinutes(1)) }
            }
        val saved = assertIs<QuizAttemptResult.Success>(waiting.get(TIMEOUT.seconds, TimeUnit.SECONDS))

        val time =
            jdbc
                .sql("SELECT created_at FROM quiz_attempts WHERE id = :id")
                .param("id", saved.value.attemptId)
                .query(OffsetDateTime::class.java)
                .single()
        assertEquals(clock.instant(), time.toInstant())
    }

    @Test
    fun `nothing is saved for a deleted account and settling its dates does nothing`() {
        val id = learner("Asia/Seoul")
        deletion.delete(id)

        assertFailsWith<LearnerMissingException> { correct(id, "2032-03-09T16:00:00Z") }
        assertEquals(null, profiles.update(id, null, "America/New_York"))
    }

    @Test
    fun `corrections, answers, and time zone changes of one learner run together without a deadlock`() {
        val id = learner("Asia/Seoul")
        val quizzes = List(2) { quiz() }
        val zones = listOf("America/New_York", "Asia/Seoul", "Asia/Kathmandu", "Pacific/Auckland")
        val work =
            (0 until 40).flatMap { round ->
                val (quiz, choice) = quizzes[round % 2]
                listOf<() -> Any?>(
                    { correct(id, "2032-03-09T16:00:00Z") },
                    { attempts(QuizAttemptInput(id, quiz, choice)) },
                    { profiles.update(id, null, zones[round % zones.size]) },
                    { transactions.execute { fromPreviousImage(id, "2032-03-09T16:00:00Z") } },
                )
            }

        val pool = Executors.newFixedThreadPool(8)
        try {
            pool.invokeAll(work.map { Callable { it() } }).forEach { it.get(TIMEOUT.seconds, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(120, days(id).size)
        assertEquals(0, wrongDates(id))
    }

    @Test
    fun `an account can be deleted while its learner is active`() {
        repeat(10) {
            val id = learner("Asia/Seoul")
            val (quiz, choice) = quiz()
            val work =
                List(6) { index ->
                    executor.submit(
                        Callable {
                            runCatching {
                                if (index % 2 == 0) {
                                    correct(id, "2032-03-09T16:00:00Z")
                                } else {
                                    attempts(QuizAttemptInput(id, quiz, choice))
                                }
                            }.exceptionOrNull()
                        },
                    )
                }

            assertTrue(deletion.delete(id))

            val failures = work.mapNotNull { it.get(TIMEOUT.seconds, TimeUnit.SECONDS) }
            assertEquals(emptyList(), failures.filterNot { it is LearnerMissingException })
            assertEquals(emptyList(), days(id))
        }
    }

    private fun user(): Long {
        val subject = "learning-day-${UUID.randomUUID()}"
        val profile = OidcIdentityProfile(GOOGLE_ISSUER, subject, "$subject@example.com", true, "Learning day test", null)
        return identities.resolveOrCreate(profile).id.also { userIds.add(it) }
    }

    private fun learner(timeZone: String): Long =
        user().also { assertNotNull(profiles.completeOnboarding(it, UserLevel.BEGINNER, timeZone)) }

    private fun correct(
        userId: Long,
        at: String,
    ) = corrections.persist(
        CorrectionPersistenceInput(
            userId,
            CorrectionInputType.TEXT,
            "학습 문장",
            CorrectionResult("학습 문장", "Already correct.", emptyList()),
            Instant.parse(at),
        ),
    )

    /** The image before V16 names only these columns. */
    private fun fromPreviousImage(
        userId: Long,
        at: String,
    ) = jdbc
        .sql(
            """
            WITH correction AS (
                INSERT INTO corrections (user_id, input_type, original_text, corrected_text)
                VALUES (:userId, 'text', '원문', '교정')
                RETURNING id
            )
            INSERT INTO learning_activities (user_id, correction_id, occurred_at)
            SELECT :userId, id, CAST(:at AS timestamptz) FROM correction
            """.trimIndent(),
        ).param("userId", userId)
        .param("at", at)
        .update()

    private fun quiz(): Pair<Long, Long> {
        val marker = UUID.randomUUID().toString()
        val content =
            QuizContent(
                GrammarTag.PARTICLE_OBJECT,
                UserLevel.BEGINNER,
                "Choose.",
                "문장 $marker",
                (0..3).map { QuizChoiceContent("답 $marker $it", it == 1, it) },
                "Explanation.",
            )
        val id = commands.createDraft(content, clock.instant()).quizId
        quizIds.add(id)
        commands.approveDraft(id, clock.instant())
        val choice =
            jdbc
                .sql("SELECT id FROM quiz_choices WHERE quiz_question_id = :id AND sort_order = 0")
                .param("id", id)
                .query(Long::class.java)
                .single()
        return id to choice
    }

    private fun days(userId: Long): List<Pair<String?, String?>> =
        jdbc
            .sql("SELECT local_date::text, time_zone FROM learning_activities WHERE user_id = :userId ORDER BY occurred_at, id")
            .param("userId", userId)
            .query { row, _ -> row.getString(1) to row.getString(2) }
            .list()

    private fun wrongDates(userId: Long): Int =
        jdbc
            .sql(
                """
                SELECT count(*) FROM learning_activities
                WHERE user_id = :userId AND local_date IS NOT NULL
                  AND local_date IS DISTINCT FROM (occurred_at AT TIME ZONE time_zone)::date
                """.trimIndent(),
            ).param("userId", userId)
            .query(Int::class.java)
            .single()

    private fun rhythmDates(
        userId: Long,
        requested: String,
        now: String,
    ): Set<String> =
        history
            .calendar(userId, requested, Instant.parse(now))
            .activeDates
            .map(LocalDate::toString)
            .toSet()
}
