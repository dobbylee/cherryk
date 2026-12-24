package io.github.dobbylee.cherryk.domain.quiz

enum class QuizStatus(
    val databaseValue: String,
) {
    DRAFT("draft"),
    APPROVED("approved"),
    RETIRED("retired"),
    REJECTED("rejected"),
    ;

    companion object {
        fun fromDatabase(value: String): QuizStatus =
            entries.firstOrNull { it.databaseValue == value }
                ?: throw IllegalArgumentException("Unknown quiz status: $value")
    }
}

enum class QuizRejectionReason(
    val databaseValue: String,
) {
    WRONG_ANSWER("wrong_answer"),
    MULTIPLE_CORRECT("multiple_correct"),
    UNNATURAL("unnatural"),
    DUPLICATE("duplicate"),
    LEVEL_MISMATCH("level_mismatch"),
    OFF_TARGET("off_target"),
    OTHER("other"),
    ;

    companion object {
        fun fromDatabase(value: String): QuizRejectionReason =
            fromDatabaseOrNull(value)
                ?: throw IllegalArgumentException("Unknown quiz rejection reason: $value")

        fun fromDatabaseOrNull(value: String): QuizRejectionReason? =
            entries.firstOrNull { it.databaseValue == value }
    }
}

enum class QuizSource(
    val databaseValue: String,
) {
    AI_DRAFT("ai_draft"),
    SEED("seed"),
    ;

    companion object {
        fun fromDatabase(value: String): QuizSource =
            entries.firstOrNull { it.databaseValue == value }
                ?: throw IllegalArgumentException("Unknown quiz source: $value")
    }
}

enum class QuizType(
    val databaseValue: String,
) {
    GRAMMAR("grammar"),
    VOCABULARY("vocabulary"),
    ;

    companion object {
        fun fromDatabase(value: String): QuizType =
            entries.firstOrNull { it.databaseValue == value }
                ?: throw IllegalArgumentException("Unknown quiz type: $value")

        fun fromDatabaseOrNull(value: String): QuizType? =
            entries.firstOrNull { it.databaseValue == value }
    }
}
