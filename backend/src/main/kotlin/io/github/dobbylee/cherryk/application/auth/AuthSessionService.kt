package io.github.dobbylee.cherryk.application.auth

import org.springframework.transaction.PlatformTransactionManager
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

sealed interface SignInResult {
    data class SignedIn(
        val session: SessionOwner,
        val refreshToken: RefreshToken,
    ) : SignInResult

    /** The account was deleted before the sign-in finished. Nothing was changed. */
    data object UserMissing : SignInResult
}

sealed interface RefreshResult {
    data class Rotated(
        val session: SessionOwner,
        val refreshToken: RefreshToken,
    ) : RefreshResult

    /** A repeat of the last request. Carries the same token that request returned. */
    data class Repeated(
        val session: SessionOwner,
        val refreshToken: RefreshToken,
    ) : RefreshResult

    data object Unknown : RefreshResult

    data object Expired : RefreshResult

    /** A used token came back. The device session is already deleted. */
    data object Reused : RefreshResult

    /** No configured key derives the current token. The session is unchanged. */
    data object Unavailable : RefreshResult
}

/**
 * Signs devices in and out and rotates their refresh tokens.
 *
 * Lock order is always `users`, then `auth_sessions`, then `user_roles`. Token rows are read only
 * while the session row is locked, because an earlier unlocked read may be stale
 * after waiting. Outcomes are return values: an exception would roll back the
 * deletion of a reused session.
 */
class AuthSessionService(
    private val store: AuthSessionStore,
    private val tokenDeriver: RefreshTokenDeriver,
    private val adminBootstrap: AdminBootstrap,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
    private val random: SecureRandom = SecureRandom(),
) {
    private val transactions = OwnedTransactions(transactionManager)

    /** [presentedToken] is this browser's previous session, which is replaced. */
    fun signIn(
        userId: Long,
        identity: SignInIdentity,
        deviceName: DeviceName,
        presentedToken: RefreshToken?,
    ): SignInResult =
        transactions.execute {
            val replaced = presentedToken?.let { store.findOwnerByTokenHash(it.sha256()) }
            val lockedUsers =
                setOfNotNull(userId, replaced?.userId)
                    .sorted()
                    .filter { store.lockUser(it, UserRowLock.EXISTS) }
            if (userId !in lockedUsers) {
                return@execute SignInResult.UserMissing
            }
            if (replaced != null && store.lockSession(replaced.sessionId) != null) {
                store.deleteSession(replaced.sessionId)
            }
            val now = now()
            if (adminBootstrap.grantIfListed(userId, identity, now)) {
                store.recordEvent(userId, null, AuthEventType.ADMIN_GRANTED, now)
            }
            store.deleteSpringSessions(userId)

            val token = RefreshToken.generate(random)
            val sessionId = store.createSession(userId, identity.loginMethod, deviceName, now, now + SESSION_LIFETIME)
            store.createToken(sessionId, FIRST_GENERATION, token.sha256(), now)
            store.recordEvent(userId, sessionId, AuthEventType.SIGNED_IN, now)
            SignInResult.SignedIn(SessionOwner(sessionId, userId), token)
        }

    fun refresh(
        presentedToken: RefreshToken,
        deviceName: DeviceName,
    ): RefreshResult =
        transactions.execute {
            val hash = presentedToken.sha256()
            val session = store.findOwnerByTokenHash(hash) ?: return@execute RefreshResult.Unknown
            if (!store.lockUser(session.userId, UserRowLock.UPDATE)) {
                return@execute RefreshResult.Unknown
            }
            val expiresAt = store.lockSession(session.sessionId) ?: return@execute RefreshResult.Unknown

            val now = now()
            val presented = store.findToken(hash) ?: return@execute RefreshResult.Unknown
            if (now >= expiresAt) {
                store.deleteSession(session.sessionId)
                return@execute RefreshResult.Expired
            }
            if (presented.consumedAt == null) {
                val next = RefreshToken.fromBytes(tokenDeriver.nextTokens(presentedToken.copyBytes()).first())
                store.consumeToken(presented.id, now)
                store.createToken(session.sessionId, presented.generation + 1, next.sha256(), now)
                store.extendSession(session.sessionId, deviceName, now, now + SESSION_LIFETIME)
                store.recordUserSeen(session.userId, now)
                return@execute RefreshResult.Rotated(session, next)
            }
            val current = store.findActiveToken(session.sessionId)
            if (current != null &&
                presented.generation == current.generation - 1 &&
                Duration.between(presented.consumedAt, now) <= REPEAT_GRACE
            ) {
                val next =
                    tokenDeriver
                        .nextTokens(presentedToken.copyBytes())
                        .map(RefreshToken::fromBytes)
                        .firstOrNull { MessageDigest.isEqual(it.sha256(), current.hash) }
                return@execute if (next == null) {
                    RefreshResult.Unavailable
                } else {
                    RefreshResult.Repeated(session, next)
                }
            }
            store.recordEvent(session.userId, session.sessionId, AuthEventType.REFRESH_REUSE_DETECTED, now)
            store.deleteSession(session.sessionId)
            RefreshResult.Reused
        }

    /**
     * Signs this device out. A used [refreshToken] still identifies its session and
     * is not treated as reuse. [accessSession] comes from a verified access token
     * and is used only when the refresh token matches no session. Returns false when
     * neither does, which is still a successful sign-out for the caller.
     */
    fun signOut(
        refreshToken: RefreshToken?,
        accessSession: SessionOwner?,
    ): Boolean =
        transactions.execute {
            val session =
                refreshToken?.let { store.findOwnerByTokenHash(it.sha256()) }
                    ?: accessSession
                    ?: return@execute false
            endSession(session, AuthEventType.SIGNED_OUT)
        }

    /** The signed-in devices of [userId], most recently used first. */
    fun list(userId: Long): List<DeviceSession> = store.findSessions(userId, now())

    /** Signs one device out. Returns false when [userId] has no such session. */
    fun revoke(
        userId: Long,
        sessionId: Long,
    ): Boolean = transactions.execute { endSession(SessionOwner(sessionId, userId), AuthEventType.SESSION_REVOKED) }

    private fun endSession(
        session: SessionOwner,
        reason: AuthEventType,
    ): Boolean {
        if (store.findOwner(session.sessionId) != session ||
            !store.lockUser(session.userId, UserRowLock.EXISTS) ||
            store.lockSession(session.sessionId) == null
        ) {
            return false
        }
        store.deleteSession(session.sessionId)
        store.recordEvent(session.userId, session.sessionId, reason, now())
        return true
    }

    // PostgreSQL keeps microseconds, so comparisons use the same precision.
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private companion object {
        const val FIRST_GENERATION = 1
        val SESSION_LIFETIME: Duration = Duration.ofDays(90)
        val REPEAT_GRACE: Duration = Duration.ofSeconds(10)
    }
}
