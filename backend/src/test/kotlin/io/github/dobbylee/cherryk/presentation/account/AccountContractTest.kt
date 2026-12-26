package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.application.account.AccountProfile
import io.github.dobbylee.cherryk.application.auth.DeviceSession
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountContractTest {
    private val objectMapper = jacksonObjectMapper()
    private val fixtures = ClassPathResource("account.json").inputStream.use(objectMapper::readTree)
    private val profile =
        AccountProfile(
            userId = 1,
            displayName = "Cherry",
            email = "cherry@example.com",
            image = null,
            level = UserLevel.BEGINNER,
            timeZone = "Europe/Paris",
            ageConfirmedAt = Instant.parse("2026-12-25T00:00:00Z"),
            createdAt = Instant.parse("2026-07-24T00:00:00Z"),
        )

    @Test
    fun `responses match the shared fixture`() {
        assertEquals(fixtures["accountResponse"], json(AccountResponse.from(profile)))
        assertEquals(
            fixtures["onboardingResponse"],
            json(OnboardingResponse(AccountUserResponse.from(profile))),
        )
        assertEquals(
            fixtures["accountSessionsResponse"],
            json(
                AccountSessionsResponse.from(
                    listOf(
                        deviceSession(12, "Chrome on macOS", "2026-12-01T09:00:00Z", "2026-12-25T08:30:00.123456Z"),
                        deviceSession(7, "Unknown device", "2026-11-20T21:15:00Z", "2026-11-20T21:15:00Z"),
                    ),
                    currentSessionId = 12,
                ),
            ),
        )
        assertTrue(AccountUserResponse.from(profile.copy(ageConfirmedAt = null)).onboardingRequired)
    }

    @Test
    fun `valid requests are read from the shared fixture`() {
        assertEquals(
            listOf(
                AccountUpdateRequest(UserLevel.INTERMEDIATE, null),
                AccountUpdateRequest(null, "Europe/Paris"),
                AccountUpdateRequest(UserLevel.LOWER_INTERMEDIATE, "Europe/Paris"),
                AccountUpdateRequest(null, "Europe/Paris", userId = "1"),
            ),
            fixtures["accountUpdateRequests"].values().map(AccountUpdateRequest::fromJson),
        )
        assertEquals(
            OnboardingRequest("1", UserLevel.BEGINNER, "Europe/Paris"),
            OnboardingRequest.fromJson(fixtures["onboardingRequest"]),
        )
    }

    @Test
    fun `invalid requests are rejected`() {
        val notAnObject = objectMapper.readTree("[]")
        (fixtures["invalidAccountUpdateRequests"].values() + notAnObject).forEach {
            assertNull(AccountUpdateRequest.fromJson(it), it.toString())
        }
        (fixtures["invalidOnboardingRequests"].values() + notAnObject).forEach {
            assertNull(OnboardingRequest.fromJson(it), it.toString())
        }
    }

    private fun deviceSession(
        id: Long,
        deviceName: String,
        createdAt: String,
        lastUsedAt: String,
    ) = DeviceSession(id, deviceName, Instant.parse(createdAt), Instant.parse(lastUsedAt))

    private fun json(value: Any): JsonNode = objectMapper.valueToTree(value)
}
