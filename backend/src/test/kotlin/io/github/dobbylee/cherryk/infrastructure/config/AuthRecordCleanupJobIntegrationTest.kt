package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.config.FixedDelayTask
import org.springframework.scheduling.config.ScheduledTaskHolder
import java.time.Duration
import kotlin.test.assertEquals

class AuthRecordCleanupJobIntegrationTest(
    @Autowired private val job: AuthRecordCleanupJob,
    @Autowired private val scheduled: List<ScheduledTaskHolder>,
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
    fun `a failed run is reported once without a request and keeps the last success`() {
        job.run()
        val before = lastSuccess()
        clock.advance(Duration.ofHours(1))
        faults.databaseDown = true

        job.run()

        assertEquals(before, lastSuccess())
        val report = reportedErrors().single()
        assertEquals(null, report.tag("http.status_code"))
        assertEquals("CannotCreateTransactionException", report.exceptionTypes.last())
    }

    private fun lastSuccess(): Double = meters.get("cherryk.auth.cleanup.last.success").gauge().value()
}
