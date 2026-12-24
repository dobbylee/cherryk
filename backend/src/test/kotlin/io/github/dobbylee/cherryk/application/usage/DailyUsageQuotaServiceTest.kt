package io.github.dobbylee.cherryk.application.usage

import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DailyUsageQuotaServiceTest {
    private val clock =
        Clock.fixed(Instant.parse("2026-07-25T23:59:59Z"), ZoneOffset.UTC)

    @Test
    fun `uses the UTC date and configured feature units`() {
        val store = RecordingUsageStore(outcome = UsageReserveOutcome.Reserved(41))
        val service =
            DailyUsageQuotaService(
                store = store,
                limitPolicy = DailyUsageLimitPolicy { 60 },
                globalLimitPolicy = GlobalDailyUsageLimitPolicy { 500 },
                clock = clock,
            )

        val reservation =
            service.reserve(
                userId = 7,
                feature = UsageFeature.SPEECH_TRANSCRIPTION,
                units = 30,
            )

        assertEquals(
            ReserveCall(
                userId = 7,
                usageDate = LocalDate.parse("2026-07-25"),
                feature = UsageFeature.SPEECH_TRANSCRIPTION,
                units = 30,
                limit = 60,
                globalLimit = 500,
                now = clock.instant(),
            ),
            store.reserveCalls.single(),
        )
        assertEquals(
            UsageReservation(41, UsageFeature.SPEECH_TRANSCRIPTION, 30),
            reservation,
        )
    }

    @Test
    fun `rejects disabled exhausted and invalid usage before a provider can run`() {
        val disabledStore = RecordingUsageStore(outcome = UsageReserveOutcome.Reserved(1))
        val disabledService =
            DailyUsageQuotaService(
                store = disabledStore,
                limitPolicy = DailyUsageLimitPolicy { 0 },
                globalLimitPolicy = GlobalDailyUsageLimitPolicy { 500 },
                clock = clock,
            )
        assertFailsWith<UsageLimitExceededException> {
            disabledService.reserve(7, UsageFeature.OCR, 1)
        }
        assertEquals(0, disabledStore.reserveCalls.size)

        val exhaustedService =
            DailyUsageQuotaService(
                store = RecordingUsageStore(outcome = UsageReserveOutcome.UserLimitReached),
                limitPolicy = DailyUsageLimitPolicy { 10 },
                globalLimitPolicy = GlobalDailyUsageLimitPolicy { 500 },
                clock = clock,
            )
        assertFailsWith<UsageLimitExceededException> {
            exhaustedService.reserve(7, UsageFeature.OCR, 1)
        }
        assertFailsWith<IllegalArgumentException> {
            exhaustedService.reserve(7, UsageFeature.OCR, 0)
        }
        assertFailsWith<IllegalArgumentException> {
            exhaustedService.reserve(0, UsageFeature.OCR, 1)
        }
    }

    @Test
    fun `non-positive global budget blocks the feature before any counter changes`() {
        for (globalLimit in listOf(0L, -1L)) {
            val store = RecordingUsageStore(outcome = UsageReserveOutcome.Reserved(1))
            val service =
                DailyUsageQuotaService(
                    store = store,
                    limitPolicy = DailyUsageLimitPolicy { 10 },
                    globalLimitPolicy = GlobalDailyUsageLimitPolicy { globalLimit },
                    clock = clock,
                )

            val exception =
                assertFailsWith<UsageCapacityReachedException> {
                    service.reserve(7, UsageFeature.CORRECTION, 1)
                }

            assertEquals("usage_capacity_reached", exception.code)
            assertEquals(0, store.reserveCalls.size)
        }
    }

    @Test
    fun `user limit is reported before the global budget`() {
        val store = RecordingUsageStore(outcome = UsageReserveOutcome.Reserved(1))
        val service =
            DailyUsageQuotaService(
                store = store,
                limitPolicy = DailyUsageLimitPolicy { 0 },
                globalLimitPolicy = GlobalDailyUsageLimitPolicy { 0 },
                clock = clock,
            )

        assertFailsWith<UsageLimitExceededException> {
            service.reserve(7, UsageFeature.OCR, 1)
        }
        assertEquals(0, store.reserveCalls.size)
    }

    @Test
    fun `global capacity outcome maps to a distinct error retryable at the next UTC day`() {
        val service =
            DailyUsageQuotaService(
                store = RecordingUsageStore(outcome = UsageReserveOutcome.GlobalCapacityReached),
                limitPolicy = DailyUsageLimitPolicy { 10 },
                globalLimitPolicy = GlobalDailyUsageLimitPolicy { 200 },
                clock = clock,
            )

        val exception =
            assertFailsWith<UsageCapacityReachedException> {
                service.reserve(7, UsageFeature.OCR, 1)
            }

        assertEquals(UsageFeature.OCR, exception.feature)
        assertEquals(1, exception.retryAfterSeconds)

        val morningService =
            DailyUsageQuotaService(
                store = RecordingUsageStore(outcome = UsageReserveOutcome.GlobalCapacityReached),
                limitPolicy = DailyUsageLimitPolicy { 10 },
                globalLimitPolicy = GlobalDailyUsageLimitPolicy { 200 },
                clock = Clock.fixed(Instant.parse("2026-07-25T12:00:00.500Z"), ZoneOffset.UTC),
            )
        assertEquals(
            43200,
            assertFailsWith<UsageCapacityReachedException> {
                morningService.reserve(7, UsageFeature.OCR, 1)
            }.retryAfterSeconds,
        )
    }
}

private class RecordingUsageStore(
    private val outcome: UsageReserveOutcome,
) : UsageReservationStore {
    val reserveCalls = mutableListOf<ReserveCall>()

    override fun tryReserve(
        userId: Long,
        usageDate: LocalDate,
        feature: UsageFeature,
        units: Long,
        limit: Long,
        globalLimit: Long,
        now: Instant,
    ): UsageReserveOutcome {
        reserveCalls += ReserveCall(userId, usageDate, feature, units, limit, globalLimit, now)
        return outcome
    }

    override fun tryCommit(
        reservationId: Long,
        now: Instant,
    ): Boolean = error("Not used.")

    override fun tryRelease(
        reservationId: Long,
        now: Instant,
    ): UsageReleaseResult = error("Not used.")

    override fun findStatus(reservationId: Long): UsageReservationStatus? = error("Not used.")
}

private data class ReserveCall(
    val userId: Long,
    val usageDate: LocalDate,
    val feature: UsageFeature,
    val units: Long,
    val limit: Long,
    val globalLimit: Long,
    val now: Instant,
)
