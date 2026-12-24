package io.github.dobbylee.cherryk.application.usage

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.infrastructure.persistence.jpa.UserEntity
import io.github.dobbylee.cherryk.infrastructure.persistence.jpa.UserJpaRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "cherryk.usage.daily-limits.ocr=2",
        "cherryk.usage.daily-limits.correction=10",
        "cherryk.usage.global-daily-limits.ocr=5",
        "cherryk.usage.global-daily-limits.correction=3",
    ],
)
@Import(GlobalBudgetClockConfiguration::class)
class GlobalUsageBudgetIntegrationTest(
    @Autowired private val quota: UsageQuota,
    @Autowired private val userRepository: UserJpaRepository,
    @Autowired private val jdbcClient: JdbcClient,
) : PostgreSqlIntegrationTest() {
    @BeforeEach
    fun resetGlobalCounters() {
        jdbcClient
            .sql("DELETE FROM global_usage_counters WHERE usage_date = '$GLOBAL_BUDGET_DATE'")
            .update()
    }

    @Test
    fun `concurrent reservations across users never exceed the global budget`() {
        val users = (1..4).map { userRepository.save(UserEntity(displayName = "Global $it")) }
        val threadCount = 20
        val executor = Executors.newFixedThreadPool(threadCount)
        val ready = CountDownLatch(threadCount)
        val start = CountDownLatch(1)
        try {
            val futures =
                (0 until threadCount).map { index ->
                    val user = users[index % users.size]
                    executor.submit<Result<UsageReservation>> {
                        ready.countDown()
                        start.await()
                        runCatching { quota.reserve(user.id, UsageFeature.OCR, 1) }
                    }
                }
            ready.await()
            start.countDown()
            val results = futures.map { it.get() }

            // Each user may reserve 2 and the service may reserve 5 in total,
            // so exactly 5 reservations must succeed.
            assertEquals(5, results.count { it.isSuccess })
            results.mapNotNull { it.exceptionOrNull() }.forEach { failure ->
                assertTrue(
                    failure is UsageLimitExceededException ||
                        failure is UsageCapacityReachedException,
                    "Unexpected failure: $failure",
                )
            }
            assertEquals(5, globalUnits(UsageFeature.OCR))
            val userUnits = users.map { userUnits(it.id, UsageFeature.OCR) }
            assertEquals(5, userUnits.sum())
            assertTrue(userUnits.all { it <= 2 })
            assertEquals(5, reservationCount(users.map { it.id }, UsageFeature.OCR))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `global capacity rejection leaves no partial user increment or reservation`() {
        val first = userRepository.save(UserEntity(displayName = "Capacity first"))
        val second = userRepository.save(UserEntity(displayName = "Capacity second"))
        repeat(3) { quota.reserve(first.id, UsageFeature.CORRECTION, 1) }

        val exception =
            assertFailsWith<UsageCapacityReachedException> {
                quota.reserve(second.id, UsageFeature.CORRECTION, 1)
            }

        assertEquals("usage_capacity_reached", exception.code)
        assertEquals(3, globalUnits(UsageFeature.CORRECTION))
        assertEquals(3, userUnits(first.id, UsageFeature.CORRECTION))
        assertEquals(0, userUnits(second.id, UsageFeature.CORRECTION))
        assertEquals(0, reservationCount(listOf(second.id), UsageFeature.CORRECTION))
    }

    @Test
    fun `release restores both user and global counters and frees capacity`() {
        val user = userRepository.save(UserEntity(displayName = "Release global"))
        val other = userRepository.save(UserEntity(displayName = "Release other"))
        val reservations = (1..3).map { quota.reserve(user.id, UsageFeature.CORRECTION, 1) }
        quota.commit(reservations[0])

        quota.release(reservations[1])
        quota.release(reservations[1])

        assertEquals(2, globalUnits(UsageFeature.CORRECTION))
        assertEquals(2, userUnits(user.id, UsageFeature.CORRECTION))
        val replacement = quota.reserve(other.id, UsageFeature.CORRECTION, 1)
        quota.commit(replacement)
        assertEquals(3, globalUnits(UsageFeature.CORRECTION))
        assertFailsWith<UsageCapacityReachedException> {
            quota.reserve(other.id, UsageFeature.CORRECTION, 1)
        }
    }

    @Test
    fun `release with a mismatched global counter rolls back without partial changes`() {
        val user = userRepository.save(UserEntity(displayName = "Inconsistent global"))
        val reservation = quota.reserve(user.id, UsageFeature.CORRECTION, 1)
        jdbcClient
            .sql(
                """
                UPDATE global_usage_counters
                SET units = 0
                WHERE usage_date = '$GLOBAL_BUDGET_DATE' AND feature = 'correction'
                """.trimIndent(),
            ).update()

        assertFailsWith<UsageReservationStateException> {
            quota.release(reservation)
        }

        assertEquals(1, userUnits(user.id, UsageFeature.CORRECTION))
        assertEquals(0, globalUnits(UsageFeature.CORRECTION))
        assertEquals(
            "reserved",
            jdbcClient
                .sql("SELECT status FROM usage_reservations WHERE id = :id")
                .param("id", reservation.id)
                .query(String::class.java)
                .single(),
        )
    }

    private fun globalUnits(feature: UsageFeature): Long =
        jdbcClient
            .sql(
                """
                SELECT coalesce(sum(units), 0)
                FROM global_usage_counters
                WHERE usage_date = '$GLOBAL_BUDGET_DATE' AND feature = :feature
                """.trimIndent(),
            ).param("feature", feature.databaseValue)
            .query(Long::class.java)
            .single()

    private fun userUnits(
        userId: Long,
        feature: UsageFeature,
    ): Long =
        jdbcClient
            .sql(
                """
                SELECT coalesce(sum(units), 0)
                FROM usage_counters
                WHERE user_id = :userId
                  AND usage_date = '$GLOBAL_BUDGET_DATE'
                  AND feature = :feature
                """.trimIndent(),
            ).param("userId", userId)
            .param("feature", feature.databaseValue)
            .query(Long::class.java)
            .single()

    private fun reservationCount(
        userIds: List<Long>,
        feature: UsageFeature,
    ): Int =
        jdbcClient
            .sql(
                """
                SELECT count(*)::int
                FROM usage_reservations
                WHERE user_id IN (:userIds)
                  AND usage_date = '$GLOBAL_BUDGET_DATE'
                  AND feature = :feature
                """.trimIndent(),
            ).param("userIds", userIds)
            .param("feature", feature.databaseValue)
            .query(Int::class.java)
            .single()
}

@TestConfiguration
class GlobalBudgetClockConfiguration {
    @Bean
    @Primary
    fun globalBudgetClock(): Clock = Clock.fixed(Instant.parse("${GLOBAL_BUDGET_DATE}T08:00:00Z"), ZoneOffset.UTC)
}

private const val GLOBAL_BUDGET_DATE = "2031-03-14"
