package io.github.dobbylee.cherryk.infrastructure.persistence.usage

import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageReleaseResult
import io.github.dobbylee.cherryk.application.usage.UsageReservationStatus
import io.github.dobbylee.cherryk.application.usage.UsageReservationStore
import io.github.dobbylee.cherryk.application.usage.UsageReserveOutcome
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionAspectSupport
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Repository
class JdbcUsageReservationStore(
    private val jdbcClient: JdbcClient,
) : UsageReservationStore {
    /**
     * Increments the user counter, then the service-wide counter, then records
     * the reservation. Both counters use conditional upserts so concurrent
     * reservations cannot exceed either limit. When either limit is reached the
     * surrounding transaction is marked rollback-only, so a user increment is
     * never left behind without its matching global increment.
     *
     * Lock order (user counter, then global counter) matches [tryRelease].
     */
    @Transactional
    override fun tryReserve(
        userId: Long,
        usageDate: LocalDate,
        feature: UsageFeature,
        units: Long,
        limit: Long,
        globalLimit: Long,
        now: Instant,
    ): UsageReserveOutcome {
        val timestamp = now.atOffset(ZoneOffset.UTC)
        val userIncremented =
            jdbcClient
                .sql(
                    """
                    INSERT INTO usage_counters (
                        user_id, usage_date, feature, units, updated_at
                    ) VALUES (
                        :userId, :usageDate, :feature, :units, :now
                    )
                    ON CONFLICT (user_id, usage_date, feature)
                    DO UPDATE SET
                        units = usage_counters.units + EXCLUDED.units,
                        updated_at = EXCLUDED.updated_at
                    WHERE usage_counters.units <= :limit - EXCLUDED.units
                    """.trimIndent(),
                ).param("userId", userId)
                .param("usageDate", usageDate)
                .param("feature", feature.databaseValue)
                .param("units", units)
                .param("limit", limit)
                .param("now", timestamp)
                .update() == 1
        if (!userIncremented) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
            return UsageReserveOutcome.UserLimitReached
        }

        val globalIncremented =
            jdbcClient
                .sql(
                    """
                    INSERT INTO global_usage_counters (
                        usage_date, feature, units, updated_at
                    )
                    SELECT
                        CAST(:usageDate AS date),
                        CAST(:feature AS text),
                        CAST(:units AS bigint),
                        CAST(:now AS timestamp with time zone)
                    WHERE CAST(:units AS bigint) <= CAST(:globalLimit AS bigint)
                    ON CONFLICT (usage_date, feature)
                    DO UPDATE SET
                        units = global_usage_counters.units + EXCLUDED.units,
                        updated_at = EXCLUDED.updated_at
                    WHERE global_usage_counters.units <= :globalLimit - EXCLUDED.units
                    """.trimIndent(),
                ).param("usageDate", usageDate)
                .param("feature", feature.databaseValue)
                .param("units", units)
                .param("globalLimit", globalLimit)
                .param("now", timestamp)
                .update() == 1
        if (!globalIncremented) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
            return UsageReserveOutcome.GlobalCapacityReached
        }

        val reservationId =
            jdbcClient
                .sql(
                    """
                    INSERT INTO usage_reservations (
                        user_id, usage_date, feature, units, status, created_at, updated_at
                    ) VALUES (
                        :userId, :usageDate, :feature, :units, 'reserved', :now, :now
                    )
                    RETURNING id
                    """.trimIndent(),
                ).param("userId", userId)
                .param("usageDate", usageDate)
                .param("feature", feature.databaseValue)
                .param("units", units)
                .param("now", timestamp)
                .query { resultSet, _ -> resultSet.getLong("id") }
                .single()
        return UsageReserveOutcome.Reserved(reservationId)
    }

    override fun tryCommit(
        reservationId: Long,
        now: Instant,
    ): Boolean =
        jdbcClient
            .sql(
                """
                UPDATE usage_reservations
                SET status = 'committed', updated_at = :now
                WHERE id = :reservationId
                  AND status = 'reserved'
                """.trimIndent(),
            ).param("reservationId", reservationId)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update() == 1

    override fun tryRelease(
        reservationId: Long,
        now: Instant,
    ): UsageReleaseResult =
        jdbcClient
            .sql(
                """
                WITH released_reservation AS (
                    UPDATE usage_reservations
                    SET status = 'released', updated_at = :now
                    WHERE id = :reservationId
                      AND status = 'reserved'
                    RETURNING user_id, usage_date, feature, units
                ),
                updated_counter AS (
                    UPDATE usage_counters counter
                    SET
                        units = counter.units - released.units,
                        updated_at = :now
                    FROM released_reservation released
                    WHERE counter.user_id = released.user_id
                      AND counter.usage_date = released.usage_date
                      AND counter.feature = released.feature
                      AND counter.units >= released.units
                    RETURNING counter.user_id
                ),
                updated_global_counter AS (
                    UPDATE global_usage_counters global_counter
                    SET
                        units = global_counter.units - released.units,
                        updated_at = :now
                    FROM released_reservation released
                    CROSS JOIN updated_counter
                    WHERE global_counter.usage_date = released.usage_date
                      AND global_counter.feature = released.feature
                      AND global_counter.units >= released.units
                    RETURNING global_counter.feature
                )
                SELECT
                    (SELECT count(*) FROM released_reservation) AS released_count,
                    (SELECT count(*) FROM updated_counter) AS updated_count,
                    (SELECT count(*) FROM updated_global_counter) AS updated_global_count
                """.trimIndent(),
            ).param("reservationId", reservationId)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { resultSet, _ ->
                val releasedCount = resultSet.getInt("released_count")
                val updatedCount = resultSet.getInt("updated_count")
                val updatedGlobalCount = resultSet.getInt("updated_global_count")
                when {
                    releasedCount == 0 -> UsageReleaseResult.NO_CHANGE
                    updatedCount == 1 && updatedGlobalCount == 1 -> UsageReleaseResult.RELEASED
                    else -> UsageReleaseResult.INCONSISTENT
                }
            }.single()

    override fun findStatus(reservationId: Long): UsageReservationStatus? =
        jdbcClient
            .sql(
                """
                SELECT status
                FROM usage_reservations
                WHERE id = :reservationId
                """.trimIndent(),
            ).param("reservationId", reservationId)
            .query { resultSet, _ ->
                UsageReservationStatus.fromDatabase(resultSet.getString("status"))
            }.optional()
            .orElse(null)
}
