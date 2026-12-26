package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.application.account.AccountProfile
import io.github.dobbylee.cherryk.application.auth.DeviceSession
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.domain.user.UserLevel
import tools.jackson.databind.JsonNode

/**
 * Changes at least one setting. The service checks that the time zone exists. [userId] is the
 * account that the page shows; pages from before this field do not send it.
 */
data class AccountUpdateRequest(
    val level: UserLevel?,
    val timeZone: String?,
    val userId: String? = null,
) {
    companion object {
        fun fromJson(payload: JsonNode): AccountUpdateRequest? {
            val level = payload.levelValue()
            val timeZone = payload.textValue("timeZone")
            val userId = payload.textValue("userId")?.takeIf(USER_ID::matches)
            if (
                (level == null && timeZone == null) ||
                (level == null && payload.has("level")) ||
                (timeZone == null && payload.has("timeZone")) ||
                (userId == null && payload.has("userId"))
            ) {
                return null
            }
            return AccountUpdateRequest(level, timeZone, userId)
        }
    }
}

/**
 * Exists only when the learner stated that they are 14 or older. [userId] is the account
 * that the page shows.
 */
data class OnboardingRequest(
    val userId: String,
    val level: UserLevel,
    val timeZone: String,
) {
    companion object {
        fun fromJson(payload: JsonNode): OnboardingRequest? {
            if (payload.textValue("age") != AGE_CONFIRMATION) {
                return null
            }
            return OnboardingRequest(
                userId = payload.textValue("userId")?.takeIf(USER_ID::matches) ?: return null,
                level = payload.levelValue() ?: return null,
                timeZone = payload.textValue("timeZone") ?: return null,
            )
        }
    }
}

data class AccountResponse(
    val displayName: String?,
    val email: String?,
    val image: String?,
    val level: String,
    val timeZone: String?,
    val createdAt: String,
) {
    companion object {
        fun from(profile: AccountProfile) =
            AccountResponse(
                displayName = profile.displayName,
                email = profile.email,
                image = profile.image,
                level = profile.level.databaseValue,
                timeZone = profile.timeZone,
                createdAt = profile.createdAt.toString(),
            )
    }
}

data class AccountSessionsResponse(
    val sessions: List<AccountSessionResponse>,
) {
    companion object {
        fun from(
            sessions: List<DeviceSession>,
            currentSessionId: Long,
        ) = AccountSessionsResponse(sessions.map { AccountSessionResponse.from(it, currentSessionId) })
    }
}

data class AccountSessionResponse(
    val id: String,
    val deviceName: String,
    val createdAt: String,
    val lastUsedAt: String,
    val current: Boolean,
) {
    companion object {
        fun from(
            session: DeviceSession,
            currentSessionId: Long,
        ) = AccountSessionResponse(
            id = session.id.toString(),
            deviceName = session.deviceName,
            createdAt = session.createdAt.toString(),
            lastUsedAt = session.lastUsedAt.toString(),
            current = session.id == currentSessionId,
        )
    }
}

data class OnboardingResponse(
    val user: AccountUserResponse,
)

/** The user in both the `me` and the onboarding response. */
data class AccountUserResponse(
    val id: String,
    val displayName: String?,
    val level: String,
    val timeZone: String?,
    val onboardingRequired: Boolean,
) {
    companion object {
        fun from(profile: AccountProfile) =
            AccountUserResponse(
                id = profile.userId.toString(),
                displayName = profile.displayName,
                level = profile.level.databaseValue,
                timeZone = profile.timeZone,
                onboardingRequired = profile.onboardingRequired,
            )

        fun from(principal: SignedInPrincipal) =
            AccountUserResponse(
                id = principal.applicationUser.id.toString(),
                displayName = principal.applicationUser.displayName,
                level = principal.applicationUser.level.databaseValue,
                timeZone = principal.timeZone,
                onboardingRequired = !principal.ageConfirmed,
            )
    }
}

private fun JsonNode.textValue(fieldName: String): String? =
    get(fieldName)?.takeIf(JsonNode::isString)?.stringValue()?.takeIf(String::isNotEmpty)

private fun JsonNode.levelValue(): UserLevel? =
    textValue("level")?.let { value -> UserLevel.entries.firstOrNull { it.databaseValue == value } }

private const val AGE_CONFIRMATION = "14_or_older"
private val USER_ID = Regex("[1-9][0-9]*")
