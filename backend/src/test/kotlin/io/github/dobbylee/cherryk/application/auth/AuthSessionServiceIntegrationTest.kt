package io.github.dobbylee.cherryk.application.auth

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.infrastructure.security.AuthKeys
import io.github.dobbylee.cherryk.infrastructure.security.HmacRefreshTokenDeriver
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.HexFormat
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@SpringBootTest
class AuthSessionServiceIntegrationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val transactionManager: PlatformTransactionManager,
) : PostgreSqlIntegrationTest() {
    private val auth = AuthSessionFixture(jdbcClient, transactionManager)
    private val service = auth.service

    @BeforeEach
    fun clearAuthTables() = auth.clearAuthTables()

    @Test
    fun `sign in stores a session, a hashed token, and an event`() {
        val userId = auth.createUser()
        val subject = auth.createIdentityWithSpringSession(userId)
        val otherSubject = auth.createIdentityWithSpringSession(auth.createUser())

        val signedIn = auth.signIn(userId)

        val row = sessionRow(signedIn.session.sessionId)
        assertEquals(userId, row["user_id"])
        assertEquals("google", row["login_method"])
        assertEquals("Chrome on macOS", row["device_name"])
        assertEquals(auth.clock.instant() + Duration.ofDays(90), expiresAt(signedIn.session.sessionId))
        assertContentEquals(
            signedIn.refreshToken.sha256(),
            jdbcClient
                .sql("SELECT token_hash FROM auth_refresh_tokens WHERE session_id = :id AND generation = 1")
                .param("id", signedIn.session.sessionId)
                .query(ByteArray::class.java)
                .single(),
        )
        assertEquals(listOf("signed_in"), auth.events(userId))
        assertEquals(0, auth.springSessions(subject))
        assertEquals(1, auth.springSessions(otherSubject))
    }

    @Test
    fun `sign in for a missing user changes nothing`() {
        val other = auth.signIn(auth.createUser())

        val result =
            service.signIn(Long.MAX_VALUE, SignInIdentity.Local, AuthSessionFixture.CHROME, other.refreshToken)

        assertEquals(SignInResult.UserMissing, result)
        assertEquals(1, auth.sessions(other.session.userId))
    }

    @Test
    fun `signing in again replaces only this browser's session`() {
        val userId = auth.createUser()
        val otherDevice = auth.signIn(userId)
        val previous = auth.signIn(userId)
        rotate(previous.refreshToken)

        // A used token still identifies the browser's session.
        val current = auth.signIn(userId, presentedToken = previous.refreshToken)

        assertEquals(
            setOf(otherDevice.session.sessionId, current.session.sessionId),
            sessionIds(userId),
        )
        assertEquals(0, auth.tokens(previous.session.sessionId))
    }

    @Test
    fun `signing in as another user removes the previous user's session`() {
        val first = auth.signIn(auth.createUser())
        val secondUser = auth.createUser()

        val second = auth.signIn(secondUser, presentedToken = first.refreshToken)
        assertEquals(0, auth.sessions(first.session.userId))
        assertEquals(1, auth.sessions(secondUser))

        // The other direction locks the two user rows in the same order.
        auth.signIn(first.session.userId, presentedToken = second.refreshToken)
        assertEquals(1, auth.sessions(first.session.userId))
        assertEquals(0, auth.sessions(secondUser))
    }

    @Test
    fun `refresh rotates the token and extends the session and last seen time`() {
        val signedIn = auth.signIn(auth.createUser())
        auth.clock.advance(Duration.ofDays(30))

        val rotated =
            assertIs<RefreshResult.Rotated>(service.refresh(signedIn.refreshToken, AuthSessionFixture.FIREFOX))

        assertEquals(signedIn.session, rotated.session)
        assertContentEquals(
            auth.deriver.nextTokens(signedIn.refreshToken.copyBytes()).single(),
            rotated.refreshToken.copyBytes(),
        )
        assertEquals("Firefox on Windows", sessionRow(signedIn.session.sessionId)["device_name"])
        assertEquals(auth.clock.instant() + Duration.ofDays(90), expiresAt(signedIn.session.sessionId))
        assertEquals(
            auth.clock.instant(),
            jdbcClient
                .sql("SELECT last_seen_at FROM users WHERE id = :id")
                .param("id", signedIn.session.userId)
                .query(OffsetDateTime::class.java)
                .single()
                .toInstant(),
        )
        assertIs<RefreshResult.Rotated>(refresh(rotated.refreshToken))
        assertEquals(3, auth.tokens(signedIn.session.sessionId))
    }

    @Test
    fun `the previous token repeats the same result for exactly ten seconds`() {
        val signedIn = auth.signIn(auth.createUser())
        val rotated = rotate(signedIn.refreshToken)
        auth.clock.advance(Duration.ofSeconds(10))
        val expiry = expiresAt(signedIn.session.sessionId)

        val repeated = assertIs<RefreshResult.Repeated>(refresh(signedIn.refreshToken))

        assertEquals(rotated.encode(), repeated.refreshToken.encode())
        assertEquals(2, auth.tokens(signedIn.session.sessionId))
        assertEquals(expiry, expiresAt(signedIn.session.sessionId))

        auth.clock.advance(Duration.ofNanos(1_000))
        assertEquals(RefreshResult.Reused, refresh(signedIn.refreshToken))
    }

    @Test
    fun `reuse commits the session deletion and an event`() {
        val userId = auth.createUser()
        val otherDevice = auth.signIn(userId)
        val signedIn = auth.signIn(userId)
        val rotated = rotate(signedIn.refreshToken)
        auth.clock.advance(Duration.ofSeconds(11))

        assertEquals(RefreshResult.Reused, refresh(signedIn.refreshToken))

        assertEquals(setOf(otherDevice.session.sessionId), sessionIds(userId))
        assertEquals(0, auth.tokens(signedIn.session.sessionId))
        assertEquals(listOf("signed_in", "signed_in", "refresh_reuse_detected"), auth.events(userId))
        assertEquals(RefreshResult.Unknown, refresh(rotated))
        assertEquals(RefreshResult.Unknown, refresh(signedIn.refreshToken))
    }

    @Test
    fun `a token two generations old is reuse even inside the grace period`() {
        val signedIn = auth.signIn(auth.createUser())
        rotate(rotate(signedIn.refreshToken))

        assertEquals(RefreshResult.Reused, refresh(signedIn.refreshToken))
        assertEquals(0, auth.sessions(signedIn.session.userId))
    }

    @Test
    fun `an unused session expires at exactly ninety days`() {
        val userId = auth.createUser()
        val kept = auth.signIn(userId)
        val expired = auth.signIn(userId)
        auth.clock.advance(Duration.ofDays(90).minusNanos(1_000))
        assertIs<RefreshResult.Rotated>(refresh(kept.refreshToken))
        auth.clock.advance(Duration.ofNanos(1_000))

        assertEquals(RefreshResult.Expired, refresh(expired.refreshToken))

        assertEquals(setOf(kept.session.sessionId), sessionIds(userId))
    }

    @Test
    fun `an unknown token changes nothing`() {
        val signedIn = auth.signIn(auth.createUser())

        assertEquals(RefreshResult.Unknown, refresh(RefreshToken.fromBytes(ByteArray(32))))
        assertEquals(1, auth.sessions(signedIn.session.userId))
    }

    @Test
    fun `a repeat still matches after the signing key changed`() {
        val signedIn = auth.signIn(auth.createUser())
        val rotated = rotate(signedIn.refreshToken)

        auth.deriver.keys = listOf("new-key", "test-key")
        val repeated = assertIs<RefreshResult.Repeated>(refresh(signedIn.refreshToken))
        assertEquals(rotated.encode(), repeated.refreshToken.encode())

        auth.deriver.keys = listOf("new-key")
        assertEquals(RefreshResult.Unavailable, refresh(signedIn.refreshToken))
        assertEquals(1, auth.sessions(signedIn.session.userId))
        assertIs<RefreshResult.Rotated>(refresh(rotated))
    }

    @Test
    fun `the configured keys rotate, repeat, and survive a key change`() {
        val oldKey = "old:" + "A".repeat(43)
        val newKey = "new:" + "B".repeat(42) + "A"

        fun serviceWith(vararg keys: String) =
            auth.service(deriver = HmacRefreshTokenDeriver(AuthKeys.parse(keys.joinToString(","))))

        val device = AuthSessionFixture.CHROME
        val signedIn = auth.signIn(auth.createUser())
        val rotated =
            assertIs<RefreshResult.Rotated>(serviceWith(oldKey).refresh(signedIn.refreshToken, device)).refreshToken

        listOf(serviceWith(oldKey), serviceWith(newKey, oldKey)).forEach { service ->
            val repeated = assertIs<RefreshResult.Repeated>(service.refresh(signedIn.refreshToken, device))
            assertEquals(rotated.encode(), repeated.refreshToken.encode())
        }
        assertEquals(RefreshResult.Unavailable, serviceWith(newKey).refresh(signedIn.refreshToken, device))

        // After the change the new key signs, and a repeat returns its token.
        val afterChange =
            assertIs<RefreshResult.Rotated>(serviceWith(newKey, oldKey).refresh(rotated, device)).refreshToken
        val repeated = assertIs<RefreshResult.Repeated>(serviceWith(newKey).refresh(rotated, device))
        assertEquals(afterChange.encode(), repeated.refreshToken.encode())
    }

    @Test
    fun `sign out accepts a used token and falls back to the access session`() {
        val userId = auth.createUser()
        val byToken = auth.signIn(userId)
        val byAccess = auth.signIn(userId)
        rotate(byToken.refreshToken)
        auth.clock.advance(Duration.ofMinutes(1))
        val unknown = RefreshToken.fromBytes(ByteArray(32))

        assertTrue(service.signOut(byToken.refreshToken, byAccess.session))
        assertEquals(setOf(byAccess.session.sessionId), sessionIds(userId))

        assertFalse(service.signOut(unknown, byAccess.session.copy(userId = auth.createUser())))
        assertTrue(service.signOut(unknown, byAccess.session))
        assertEquals(emptySet(), sessionIds(userId))

        assertFalse(service.signOut(null, byAccess.session))
        assertFalse(service.signOut(null, null))
        assertEquals(listOf("signed_in", "signed_in", "signed_out", "signed_out"), auth.events(userId))
    }

    @Test
    fun `revoking ends only a session of the same user`() {
        val userId = auth.createUser()
        val signedIn = auth.signIn(userId)

        assertFalse(service.revoke(auth.createUser(), signedIn.session.sessionId))
        assertEquals(1, auth.sessions(userId))

        assertTrue(service.revoke(userId, signedIn.session.sessionId))
        assertFalse(service.revoke(userId, signedIn.session.sessionId))
        assertEquals(RefreshResult.Unknown, refresh(signedIn.refreshToken))
        assertEquals(listOf("signed_in", "session_revoked"), auth.events(userId))
    }

    @Test
    fun `an outer transaction is refused because it could undo a revocation`() {
        val signedIn = auth.signIn(auth.createUser())

        TransactionTemplate(transactionManager).executeWithoutResult {
            assertFailsWith<IllegalStateException> { refresh(signedIn.refreshToken) }
        }
        assertIs<RefreshResult.Rotated>(refresh(signedIn.refreshToken))
    }

    @Test
    fun `no raw token is stored in any encoding`() {
        val signedIn = auth.signIn(auth.createUser())
        val rotated = rotate(signedIn.refreshToken)

        val stored =
            listOf("auth_sessions", "auth_refresh_tokens", "auth_events", "users").flatMap { table ->
                jdbcClient.sql("SELECT t::text FROM $table t").query { resultSet, _ -> resultSet.getString(1) }.list()
            }

        listOf(signedIn.refreshToken, rotated).forEach { token ->
            val hex = HexFormat.of()
            assertTrue(stored.any { hex.formatHex(token.sha256()) in it })
            assertTrue(stored.none { hex.formatHex(token.copyBytes()) in it || token.encode() in it })
        }
    }

    @Test
    fun `cleanup deletes records exactly at their retention limit`() {
        val userId = auth.createUser()
        val old = auth.signIn(userId)
        val active = rotate(old.refreshToken)
        auth.clock.advance(Duration.ofDays(89).minusNanos(1_000))
        assertEquals(AuthRecordCleanupResult(0, 0, 0), auth.cleanup().run())

        // The first generation and the sign-in event are now 89 days old.
        auth.clock.advance(Duration.ofNanos(1_000))
        assertEquals(AuthRecordCleanupResult(0, 1, 1), auth.cleanup().run())
        assertEquals(RefreshResult.Unknown, refresh(old.refreshToken))
        assertEquals(1, auth.sessions(userId))

        auth.clock.advance(Duration.ofDays(1).minusNanos(1_000))
        assertEquals(AuthRecordCleanupResult(0, 0, 0), auth.cleanup().run())
        auth.clock.advance(Duration.ofNanos(1_000))
        assertEquals(AuthRecordCleanupResult(1, 0, 0), auth.cleanup().run())
        assertEquals(RefreshResult.Unknown, refresh(active))
    }

    private fun refresh(token: RefreshToken): RefreshResult = service.refresh(token, AuthSessionFixture.CHROME)

    private fun rotate(token: RefreshToken): RefreshToken =
        assertIs<RefreshResult.Rotated>(refresh(token)).refreshToken

    private fun sessionIds(userId: Long): Set<Long> =
        jdbcClient
            .sql("SELECT id FROM auth_sessions WHERE user_id = :userId")
            .param("userId", userId)
            .query { resultSet, _ -> resultSet.getLong(1) }
            .list()
            .toSet()

    private fun sessionRow(sessionId: Long): Map<String, Any?> =
        jdbcClient
            .sql("SELECT * FROM auth_sessions WHERE id = :id")
            .param("id", sessionId)
            .query()
            .singleRow()

    private fun expiresAt(sessionId: Long): Instant =
        jdbcClient
            .sql("SELECT expires_at FROM auth_sessions WHERE id = :id")
            .param("id", sessionId)
            .query(OffsetDateTime::class.java)
            .single()
            .toInstant()
}
