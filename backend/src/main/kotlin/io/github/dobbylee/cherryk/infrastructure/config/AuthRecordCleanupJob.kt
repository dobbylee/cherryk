package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.application.auth.AuthRecordCleanup
import io.github.dobbylee.cherryk.infrastructure.errortracking.SentryErrorTracking
import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.util.concurrent.TimeUnit

/** Runs the hourly retention cleanup. Spring only logs a failed job, so this reports the failure itself. */
class AuthRecordCleanupJob(
    private val cleanup: AuthRecordCleanup,
    private val clock: Clock,
    private val metrics: AuthMetrics,
    private val errorTracking: SentryErrorTracking,
) {
    @Scheduled(initialDelay = 1, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
    fun run() {
        try {
            cleanup.run()
            metrics.recordCleanup(clock.instant())
        } catch (exception: RuntimeException) {
            logger.warn("Deleting expired authentication records failed ({}).", exception.javaClass.simpleName)
            errorTracking.report(exception)
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(AuthRecordCleanupJob::class.java)
    }
}
