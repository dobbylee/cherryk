package io.github.dobbylee.cherryk.application.usage

import org.junit.jupiter.api.Test
import org.springframework.dao.CannotAcquireLockException
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.UncategorizedSQLException
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DeadlockRetryingUsageQuotaTest {
    private val failures = ArrayDeque<RuntimeException>()
    private val calls = mutableListOf<String>()
    private val reservation = UsageReservation(1, UsageFeature.CORRECTION, 1)
    private val quota =
        DeadlockRetryingUsageQuota(
            object : UsageQuota {
                override fun reserve(
                    userId: Long,
                    feature: UsageFeature,
                    units: Long,
                ) = answer("reserve", reservation)

                override fun commit(reservation: UsageReservation) = answer("commit", Unit)

                override fun release(reservation: UsageReservation) = answer("release", Unit)

                private fun <T> answer(
                    call: String,
                    value: T,
                ): T {
                    calls += call
                    failures.removeFirstOrNull()?.let { throw it }
                    return value
                }
            },
        )

    @Test
    fun `reserving and releasing survive one deadlock`() {
        failures += deadlock()
        assertEquals(reservation, quota.reserve(1, UsageFeature.CORRECTION, 1))
        failures += deadlock()
        quota.release(reservation)

        assertEquals(listOf("reserve", "reserve", "release", "release"), calls)
    }

    @Test
    fun `a second deadlock and other failures are passed on`() {
        failures += listOf(deadlock(), deadlock())
        assertFailsWith<CannotAcquireLockException> { quota.reserve(1, UsageFeature.CORRECTION, 1) }
        failures += UncategorizedSQLException("reserve", null, SQLException("simulated", "23503"))
        assertFailsWith<DataAccessException> { quota.reserve(1, UsageFeature.CORRECTION, 1) }
        failures += UsageLimitExceededException(UsageFeature.CORRECTION)
        assertFailsWith<UsageLimitExceededException> { quota.reserve(1, UsageFeature.CORRECTION, 1) }

        assertEquals(4, calls.size)
    }

    private fun deadlock() = CannotAcquireLockException("simulated", SQLException("simulated", "40P01"))
}
