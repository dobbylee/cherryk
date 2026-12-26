package io.github.dobbylee.cherryk.application.account

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.LockObserver
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.auth.TIMEOUT
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.infrastructure.persistence.account.JdbcAccountProfileStore
import io.github.dobbylee.cherryk.infrastructure.persistence.jpa.UserJpaRepository
import io.github.dobbylee.cherryk.learning.api.ActivityDates
import io.github.dobbylee.cherryk.support.MutableClock
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest
class AccountProfileServiceIntegrationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val identityResolver: OidcIdentityResolver,
    @Autowired private val userRepository: UserJpaRepository,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val activityDates: ActivityDates,
    @Autowired transactionManager: PlatformTransactionManager,
    @Autowired dataSource: HikariDataSource,
) : PostgreSqlIntegrationTest() {
    private val clock = MutableClock(START)
    private val service = AccountProfileService(JdbcAccountProfileStore(jdbcClient), activityDates, clock, transactionManager)
    private val transactions = TransactionTemplate(transactionManager)
    private val locks = LockObserver(dataSource)
    private val executor = Executors.newSingleThreadExecutor()

    @AfterEach
    fun stopThread() {
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
    }

    @Test
    fun `a new account needs onboarding and has no time zone`() {
        val profile = assertNotNull(service.find(signIn(newSubject())))

        assertEquals("Google name", profile.displayName)
        assertEquals(UserLevel.BEGINNER, profile.level)
        assertNull(profile.timeZone)
        assertNull(profile.ageConfirmedAt)
        assertTrue(profile.onboardingRequired)
    }

    @Test
    fun `onboarding again changes the settings but keeps the first age confirmation`() {
        val userId = signIn(newSubject())
        val other = service.find(signIn(newSubject()))

        val first = assertNotNull(service.completeOnboarding(userId, UserLevel.INTERMEDIATE, "Europe/Paris"))
        assertEquals(UserLevel.INTERMEDIATE, first.level)
        assertEquals("Europe/Paris", first.timeZone)
        assertEquals(START, first.ageConfirmedAt)
        assertFalse(first.onboardingRequired)

        clock.advance(Duration.ofHours(1))
        val second = service.completeOnboarding(userId, UserLevel.BEGINNER, "Asia/Kathmandu")
        assertEquals(first.copy(level = UserLevel.BEGINNER, timeZone = "Asia/Kathmandu"), second)
        assertEquals(second, service.find(userId))
        assertEquals(other, other?.let { service.find(it.userId) })
    }

    @Test
    fun `an update changes only the given settings and never confirms the age`() {
        val userId = signIn(newSubject())
        val before = assertNotNull(service.find(userId))

        val levelChanged = service.update(userId, UserLevel.LOWER_INTERMEDIATE, null)
        assertEquals(before.copy(level = UserLevel.LOWER_INTERMEDIATE), levelChanged)

        val zoneChanged = service.update(userId, null, "America/New_York")
        assertEquals(levelChanged?.copy(timeZone = "America/New_York"), zoneChanged)
        assertEquals(zoneChanged, service.find(userId))
    }

    @Test
    fun `an old zone name from a browser is stored as the current name`() {
        val userId = signIn(newSubject())

        assertEquals("Asia/Kolkata", service.completeOnboarding(userId, UserLevel.BEGINNER, "Asia/Calcutta")?.timeZone)
        assertEquals("Europe/Kyiv", service.update(userId, null, "Europe/Kiev")?.timeZone)
        assertEquals("Europe/Kyiv", service.find(userId)?.timeZone)
    }

    // "localtime" exists only in PostgreSQL and "SystemV/EST5EDT" only in Java.
    @ParameterizedTest
    @ValueSource(
        strings = [
            "", " ", "Unknown/Zone", "+09:00", "UTC+9", "GMT+09:00", "Z",
            "europe/paris", " Europe/Paris", "localtime", "SystemV/EST5EDT",
        ],
    )
    fun `an unsupported time zone is rejected and changes nothing`(timeZone: String) {
        val userId = signIn(newSubject())
        val before = service.find(userId)

        assertFailsWith<InvalidAccountTimeZone> { service.update(userId, UserLevel.INTERMEDIATE, timeZone) }
        assertFailsWith<InvalidAccountTimeZone> {
            service.completeOnboarding(userId, UserLevel.INTERMEDIATE, timeZone)
        }

        assertEquals(before, service.find(userId))
    }

    @Test
    fun `a deleted account is reported as missing`() {
        val userId = signIn(newSubject())
        jdbcClient.sql("DELETE FROM users WHERE id = :id").param("id", userId).update()

        assertNull(service.find(userId))
        assertNull(service.update(userId, UserLevel.INTERMEDIATE, null))
        assertNull(service.completeOnboarding(userId, UserLevel.INTERMEDIATE, "Europe/Paris"))
    }

    @Test
    fun `a sign in that read the account earlier keeps settings changed meanwhile`() {
        val subject = newSubject()
        val userId = signIn(subject)

        transactions.executeWithoutResult {
            assertEquals(UserLevel.BEGINNER, userRepository.findById(userId).orElseThrow().level)
            val onboarding =
                executor.submit<AccountProfile?> {
                    service.completeOnboarding(userId, UserLevel.INTERMEDIATE, "Europe/Paris")
                }
            assertNotNull(onboarding.get(TIMEOUT.seconds, TimeUnit.SECONDS))
            signIn(subject, displayName = "New Google name")
        }

        assertOnboardedAndRefreshed(userId)
    }

    @Test
    fun `settings changed while a sign in holds the account are kept with the refreshed profile`() {
        val subject = newSubject()
        val userId = signIn(subject)

        val onboarding =
            transactions.execute {
                signIn(subject, displayName = "New Google name")
                entityManager.flush()
                executor
                    .submit<AccountProfile?> {
                        service.completeOnboarding(userId, UserLevel.INTERMEDIATE, "Europe/Paris")
                    }.also { locks.awaitBlocked(1) }
            }

        assertEquals("New Google name", onboarding.get(TIMEOUT.seconds, TimeUnit.SECONDS)?.displayName)
        assertOnboardedAndRefreshed(userId)
    }

    private fun assertOnboardedAndRefreshed(userId: Long) {
        val profile = assertNotNull(service.find(userId))
        assertEquals("New Google name", profile.displayName)
        assertEquals(UserLevel.INTERMEDIATE, profile.level)
        assertEquals("Europe/Paris", profile.timeZone)
        assertEquals(START, profile.ageConfirmedAt)
    }

    private fun newSubject() = "profile-${UUID.randomUUID()}"

    private fun signIn(
        subject: String,
        displayName: String = "Google name",
    ): Long =
        identityResolver
            .resolveOrCreate(
                OidcIdentityProfile(
                    issuer = GOOGLE_ISSUER,
                    subject = subject,
                    email = "$subject@example.com",
                    emailVerified = true,
                    displayName = displayName,
                    image = null,
                ),
            ).id

    private companion object {
        val START: Instant = Instant.parse("2032-05-01T00:00:00Z")
    }
}
