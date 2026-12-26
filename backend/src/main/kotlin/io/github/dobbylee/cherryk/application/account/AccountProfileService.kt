package io.github.dobbylee.cherryk.application.account

import io.github.dobbylee.cherryk.application.auth.OwnedTransactions
import io.github.dobbylee.cherryk.domain.time.currentTimeZoneName
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.learning.api.ActivityDates
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Optional

data class AccountProfile(
    val userId: Long,
    val displayName: String?,
    val email: String?,
    val image: String?,
    val level: UserLevel,
    val timeZone: String?,
    val ageConfirmedAt: Instant?,
    val createdAt: Instant,
) {
    val onboardingRequired: Boolean
        get() = ageConfirmedAt == null
}

interface AccountProfileStore {
    fun find(userId: Long): AccountProfile?

    fun supportsTimeZone(timeZone: String): Boolean

    /** The only place that writes an account's time zone. */
    fun changeTimeZone(
        userId: Long,
        timeZone: String,
        now: Instant,
    )

    fun changeLevel(
        userId: Long,
        level: UserLevel,
        now: Instant,
    )

    /** Keeps the first confirmation time when called again. */
    fun confirmAge(
        userId: Long,
        now: Instant,
    )
}

class InvalidAccountTimeZone : RuntimeException("A supported IANA time zone is required.")

/** Reads and changes the settings a learner owns. Every function returns null when the account is gone. */
class AccountProfileService(
    private val store: AccountProfileStore,
    private val activityDates: ActivityDates,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = OwnedTransactions(transactionManager)

    fun find(userId: Long): AccountProfile? = store.find(userId)

    /** Changes the given settings and leaves the others as they are. */
    fun update(
        userId: Long,
        level: UserLevel?,
        timeZone: String?,
    ): AccountProfile? {
        val supportedTimeZone = timeZone?.let(::supportedTimeZone)
        return change(userId) { now ->
            supportedTimeZone?.let { changeTimeZone(userId, it, now) }
            level?.let { store.changeLevel(userId, it, now) }
        }
    }

    /** Call only after the learner stated that they are 14 or older. */
    fun completeOnboarding(
        userId: Long,
        level: UserLevel,
        timeZone: String,
    ): AccountProfile? {
        val supportedTimeZone = supportedTimeZone(timeZone)
        return change(userId) { now ->
            changeTimeZone(userId, supportedTimeZone, now)
            store.changeLevel(userId, level, now)
            store.confirmAge(userId, now)
        }
    }

    private fun changeTimeZone(
        userId: Long,
        timeZone: String,
        now: Instant,
    ) {
        activityDates.settle(userId, timeZone)
        store.changeTimeZone(userId, timeZone, now)
    }

    private fun change(
        userId: Long,
        block: (now: Instant) -> Unit,
    ): AccountProfile? =
        transactions
            .execute {
                block(clock.instant())
                Optional.ofNullable(store.find(userId))
            }.orElse(null)

    // Same rule as LearningRhythmService: both Java and PostgreSQL calculate dates with it.
    private fun supportedTimeZone(requested: String): String {
        val timeZone = currentTimeZoneName(requested)
        if (timeZone !in ZoneId.getAvailableZoneIds() || !store.supportsTimeZone(timeZone)) {
            throw InvalidAccountTimeZone()
        }
        return timeZone
    }
}
