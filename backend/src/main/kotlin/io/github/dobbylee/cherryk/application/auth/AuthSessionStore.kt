package io.github.dobbylee.cherryk.application.auth

import java.time.Instant

enum class LoginMethod(
    val databaseValue: String,
) {
    GOOGLE("google"),
    LOCAL("local"),
    ;

    companion object {
        fun fromDatabase(value: String): LoginMethod = entries.first { it.databaseValue == value }
    }
}

enum class AuthEventType(
    val databaseValue: String,
) {
    SIGNED_IN("signed_in"),
    SIGNED_OUT("signed_out"),
    SESSION_REVOKED("session_revoked"),
    REFRESH_REUSE_DETECTED("refresh_reuse_detected"),
    ADMIN_GRANTED("admin_granted"),
    DATA_EXPORTED("data_exported"),
}

/** How strongly a transaction holds the `users` row. */
enum class UserRowLock {
    /** The row must keep existing. Compatible with every lock except [DELETE]. */
    EXISTS,

    /** The transaction also updates the row. */
    UPDATE,

    /** The transaction deletes the row and waits for all of the others. */
    DELETE,
}

/** Which user a device session belongs to. Neither value ever changes. */
data class SessionOwner(
    val sessionId: Long,
    val userId: Long,
)

/** A signed-in device as its owner sees it. */
data class DeviceSession(
    val id: Long,
    val deviceName: String,
    val createdAt: Instant,
    val lastUsedAt: Instant,
)

class StoredRefreshToken(
    val id: Long,
    val generation: Int,
    val hash: ByteArray,
    val consumedAt: Instant?,
)

/**
 * Persistence for device sessions. Every caller locks `users` first and
 * `auth_sessions` second; see [AuthSessionService].
 */
interface AuthSessionStore {
    fun findOwnerByTokenHash(tokenHash: ByteArray): SessionOwner?

    fun findOwner(sessionId: Long): SessionOwner?

    /** Sessions of [userId] that have not expired, most recently used first. */
    fun findSessions(
        userId: Long,
        now: Instant,
    ): List<DeviceSession>

    /** Returns false when the user does not exist. */
    fun lockUser(
        userId: Long,
        lock: UserRowLock,
    ): Boolean

    /** Returns the expiry of the locked session, or null when it is gone. */
    fun lockSession(sessionId: Long): Instant?

    fun findToken(tokenHash: ByteArray): StoredRefreshToken?

    fun findActiveToken(sessionId: Long): StoredRefreshToken?

    fun createSession(
        userId: Long,
        loginMethod: LoginMethod,
        deviceName: DeviceName,
        now: Instant,
        expiresAt: Instant,
    ): Long

    fun extendSession(
        sessionId: Long,
        deviceName: DeviceName,
        now: Instant,
        expiresAt: Instant,
    )

    fun deleteSession(sessionId: Long)

    fun createToken(
        sessionId: Long,
        generation: Int,
        tokenHash: ByteArray,
        now: Instant,
    )

    fun consumeToken(
        tokenId: Long,
        now: Instant,
    )

    fun recordUserSeen(
        userId: Long,
        now: Instant,
    )

    /** [sessionId] is null when the event concerns the account rather than one device. */
    fun recordEvent(
        userId: Long,
        sessionId: Long?,
        type: AuthEventType,
        now: Instant,
    )

    /** When events of this type happened after [after], oldest first. */
    fun findEventTimes(
        userId: Long,
        type: AuthEventType,
        after: Instant,
    ): List<Instant>

    /** Deletes the Spring Session rows left from before the token sign-in. */
    fun deleteSpringSessions(userId: Long)

    /** Deletes the user and, through foreign keys, everything the user owns. */
    fun deleteUser(userId: Long)

    /**
     * Whether the account was created by this sign-in method, its age was never confirmed,
     * it was last active at or before [inactiveSince], and it has no learning records.
     *
     * The sign-in that creates an account also records a `signed_in` event right after it.
     * Without such an event the learner may never have seen the onboarding: the account is
     * older than the token sign-in or was created while an older version was running. Those
     * accounts never qualify, and neither do accounts whose event is gone.
     */
    fun isUnfinishedAccount(
        userId: Long,
        inactiveSince: Instant,
    ): Boolean

    /** Accounts that meet the conditions of [isUnfinishedAccount], the longest inactive first. */
    fun findUnfinishedAccounts(
        inactiveSince: Instant,
        limit: Int,
    ): List<Long>

    // Retention. Rows locked by a running request are skipped, never waited for.

    fun deleteExpiredSessions(now: Instant): Int

    fun deleteTokensConsumedUntil(limit: Instant): Int

    fun deleteEventsUntil(limit: Instant): Int
}
