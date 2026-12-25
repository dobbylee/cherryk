package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.application.auth.AuthRecordCleanup
import io.github.dobbylee.cherryk.application.auth.UnfinishedAccountCleanup
import io.github.dobbylee.cherryk.infrastructure.errortracking.SentryErrorTracking
import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.util.concurrent.TimeUnit

/** Runs the hourly retention cleanup. Spring only logs a failed job, so this reports the failure itself. */
class AuthRecordCleanupJob(
    private val cleanup: AuthRecordCleanup,
    private val unfinishedAccounts: UnfinishedAccountCleanup,
    private val clock: Clock,
    private val metrics: AuthMetrics,
    private val errorTracking: SentryErrorTracking,
    private val writeFrozen: Boolean,
) {
    @Scheduled(initialDelay = 1, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
    fun run() {
        var failed = false
        val report = { exception: RuntimeException ->
            failed = true
            logger.warn("Deleting expired records failed ({}).", exception.javaClass.simpleName)
            errorTracking.report(exception)
        }
        reporting(report) { cleanup.run() }
        // While data is frozen for a migration, its owners cannot come back either.
        if (!writeFrozen) {
            reporting(report) { deleteUnfinishedAccounts(report) }
        }
        if (!failed) {
            metrics.recordCleanup(clock.instant())
        }
    }

    private fun deleteUnfinishedAccounts(report: (RuntimeException) -> Unit) {
        val deleted = unfinishedAccounts.run(report)
        metrics.recordUnfinishedAccountsDeleted(deleted)
        if (deleted > 0) {
            logger.info("Deleted {} accounts that were never set up.", deleted)
        }
    }

    /** Keeps the failure of one task from stopping the next. */
    private fun reporting(
        report: (RuntimeException) -> Unit,
        task: () -> Unit,
    ) = try {
        task()
    } catch (exception: RuntimeException) {
        report(exception)
    }

    private companion object {
        val logger = LoggerFactory.getLogger(AuthRecordCleanupJob::class.java)
    }
}
