package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.AuthRecordCleanup
import io.github.dobbylee.cherryk.application.auth.AuthSessionStore
import io.github.dobbylee.cherryk.application.auth.UnfinishedAccountCleanup
import io.github.dobbylee.cherryk.infrastructure.errortracking.SentryErrorTracking
import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import io.github.dobbylee.cherryk.support.TestBrowser
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.scheduling.config.FixedDelayTask
import org.springframework.scheduling.config.ScheduledTaskHolder
import org.springframework.transaction.PlatformTransactionManager
import java.time.Duration
import java.time.Instant
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AuthRecordCleanupJobIntegrationTest(
    @Autowired private val job: AuthRecordCleanupJob,
    @Autowired private val scheduled: List<ScheduledTaskHolder>,
    @Autowired private val store: AuthSessionStore,
    @Autowired private val deletion: AccountDeletionService,
    @Autowired private val metrics: AuthMetrics,
    @Autowired private val errorTracking: SentryErrorTracking,
    @Autowired private val transactionManager: PlatformTransactionManager,
) : TokenAuthIntegrationTest() {
    @Test
    fun `the cleanup is scheduled every hour`() {
        val task =
            scheduled
                .flatMap { it.scheduledTasks }
                .map { it.task }
                .filterIsInstance<FixedDelayTask>()
                .single { it.toString().contains(AuthRecordCleanupJob::class.simpleName!!) }

        assertEquals(Duration.ofMinutes(1), task.initialDelayDuration)
        assertEquals(Duration.ofHours(1), task.intervalDuration)
    }

    @Test
    fun `a run deletes expired sessions and records when it succeeded`() {
        val device = signIn()
        clock.advance(Duration.ofDays(90))

        job.run()

        assertEquals(0, authSessions(device.session.userId))
        assertEquals(clock.instant().epochSecond.toDouble(), lastSuccess())
        assertEquals(emptyList(), reportedErrors())
    }

    @Test
    fun `a failed run is reported without a request and keeps the last success`() {
        job.run()
        val before = lastSuccess()
        clock.advance(Duration.ofHours(1))
        faults.databaseDown = true

        job.run()

        assertEquals(before, lastSuccess())
        // One report for each of the two independent cleanups.
        val reports = reportedErrors()
        assertEquals(
            listOf("CannotCreateTransactionException", "CannotGetJdbcConnectionException"),
            reports.map { it.exceptionTypes.last() },
        )
        reports.forEach { assertEquals(null, it.tag("http.status_code")) }
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a run deletes an account that was never set up and logs only a number`(output: CapturedOutput) {
        job.run()
        val before = unfinishedAccountsDeleted()
        TestBrowser(port).apply { finishLogin(startLogin()) }
        assertEquals(1, accountsOf(google.subject))
        clock.advance(Duration.ofHours(24))

        job.run()

        assertEquals(0, accountsOf(google.subject))
        assertEquals(before + 1, unfinishedAccountsDeleted())
        assertContains(output.all, "Deleted 1 accounts that were never set up.")
        listOf(google.subject, google.email).forEach { assertFalse(output.all.contains(it)) }
    }

    @Test
    fun `a failure of one cleanup does not stop the other and is reported`() {
        val broken =
            object : AuthSessionStore by store {
                override fun deleteExpiredSessions(now: Instant): Int = throw IllegalStateException("records")

                override fun findUnfinishedAccounts(
                    inactiveSince: Instant,
                    limit: Int,
                ): List<Long> = throw IllegalArgumentException("accounts")
            }
        val expired = signIn()
        TestBrowser(port).apply { finishLogin(startLogin()) }
        clock.advance(Duration.ofDays(90))

        jobWith(records = broken, accounts = store).run()
        assertEquals(0, accountsOf(google.subject))
        assertEquals(listOf("IllegalStateException"), reportedErrors().single().exceptionTypes)
        assertEquals(1, authSessions(expired.session.userId))

        val before = lastSuccess()
        jobWith(records = store, accounts = broken).run()
        assertEquals(0, authSessions(expired.session.userId))
        assertEquals(listOf("IllegalArgumentException"), reportedErrors().single().exceptionTypes)
        assertEquals(before, lastSuccess())
    }

    private fun jobWith(
        records: AuthSessionStore,
        accounts: AuthSessionStore,
    ) = AuthRecordCleanupJob(
        AuthRecordCleanup(records, clock, transactionManager),
        UnfinishedAccountCleanup(accounts, deletion, clock),
        clock,
        metrics,
        errorTracking,
        writeFrozen = false,
    )

    private fun accountsOf(subject: String): Int =
        jdbcClient
            .sql("SELECT count(*) FROM user_identities WHERE subject = :subject")
            .param("subject", subject)
            .query(Int::class.java)
            .single()

    private fun unfinishedAccountsDeleted(): Double = meters.get("cherryk.auth.cleanup.unfinished.accounts").counter().count()

    private fun lastSuccess(): Double = meters.get("cherryk.auth.cleanup.last.success").gauge().value()
}
