package io.github.dobbylee.cherryk.application.account

import java.time.Instant
import java.time.LocalDate

// The records in the file a learner downloads. src/lib/contracts/account-data.ts describes
// the same format; increase the version in both when an existing field changes or goes away.
//
// The learner reads this file, so the rules for learner responses apply: no detailed
// classification of a mistake or quiz, and nothing that tells whether a choice the learner
// did not pick was right.

const val ACCOUNT_DATA_SCHEMA_VERSION = 1

data class ExportedAccount(
    val id: String,
    val displayName: String?,
    val email: String?,
    val emailVerified: Boolean,
    val image: String?,
    val level: String,
    val explanationLanguage: String,
    val timeZone: String?,
    val ageConfirmedAt: Instant?,
    val createdAt: Instant,
    val updatedAt: Instant,
    val lastActiveAt: Instant?,
)

data class ExportedIdentity(
    val issuer: String,
    val subject: String,
    val createdAt: Instant,
)

data class ExportedRole(
    val role: String,
    val grantedAt: Instant,
    val revokedAt: Instant?,
)

data class ExportedDevice(
    val id: String,
    val deviceName: String,
    val loginMethod: String,
    val createdAt: Instant,
    val lastUsedAt: Instant,
    val expiresAt: Instant,
)

data class ExportedSecurityEvent(
    val type: String,
    val deviceId: String?,
    val occurredAt: Instant,
)

data class ExportedCorrection(
    val id: String,
    val inputType: String,
    val originalText: String,
    val correctedText: String,
    val naturalText: String?,
    val explanationEn: String?,
    val createdAt: Instant,
    val mistakes: List<ExportedMistake>,
)

data class ExportedMistake(
    val tag: String,
    val category: String,
    val originalPart: String?,
    val correctedPart: String?,
    val explanationEn: String?,
    val severity: String,
)

data class ExportedQuizAttempt(
    val id: String,
    val quizId: String,
    val quizType: String,
    val tag: String,
    val category: String,
    val difficulty: String,
    val questionEn: String,
    val sentenceKo: String?,
    val selectedChoice: String,
    val isCorrect: Boolean,
    val attemptedAt: Instant,
)

data class ExportedTagStat(
    val tag: String,
    val count: Int,
    val lastSeenAt: Instant,
)

/** Exactly one of the two sources is set. */
data class ExportedLearningActivity(
    val correctionId: String?,
    val quizAttemptId: String?,
    val occurredAt: Instant,
    val localDate: LocalDate?,
    val timeZone: String?,
)

data class ExportedDailyUsage(
    val date: LocalDate,
    val feature: String,
    val units: Long,
    val updatedAt: Instant,
)

data class ExportedUsageRequest(
    val date: LocalDate,
    val feature: String,
    val units: Long,
    val status: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)
