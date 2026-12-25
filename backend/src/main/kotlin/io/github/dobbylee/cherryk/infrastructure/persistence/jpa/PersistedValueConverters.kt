package io.github.dobbylee.cherryk.infrastructure.persistence.jpa

import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.quiz.QuizRejectionReason
import io.github.dobbylee.cherryk.domain.quiz.QuizSource
import io.github.dobbylee.cherryk.domain.quiz.QuizStatus
import io.github.dobbylee.cherryk.domain.quiz.QuizType
import io.github.dobbylee.cherryk.domain.user.UserLevel
import jakarta.persistence.AttributeConverter
import jakarta.persistence.Converter

@Converter
class UserLevelConverter : AttributeConverter<UserLevel, String> {
    override fun convertToDatabaseColumn(attribute: UserLevel): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): UserLevel = UserLevel.fromDatabase(dbData)
}

@Converter
class GrammarTagConverter : AttributeConverter<GrammarTag, String> {
    override fun convertToDatabaseColumn(attribute: GrammarTag): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): GrammarTag = GrammarTag.fromDatabase(dbData)
}

@Converter
class LearningCategoryConverter : AttributeConverter<LearningCategory?, String?> {
    override fun convertToDatabaseColumn(attribute: LearningCategory?): String? = attribute?.databaseValue

    override fun convertToEntityAttribute(dbData: String?): LearningCategory? = dbData?.let(LearningCategory::fromDatabase)
}

@Converter
class DetailTagConverter : AttributeConverter<DetailTag?, String?> {
    override fun convertToDatabaseColumn(attribute: DetailTag?): String? = attribute?.databaseValue

    override fun convertToEntityAttribute(dbData: String?): DetailTag? = dbData?.let(DetailTag::fromDatabase)
}

@Converter
class ErrorPatternConverter : AttributeConverter<ErrorPattern?, String?> {
    override fun convertToDatabaseColumn(attribute: ErrorPattern?): String? = attribute?.databaseValue

    override fun convertToEntityAttribute(dbData: String?): ErrorPattern? = dbData?.let(ErrorPattern::fromDatabase)
}

@Converter
class CorrectionInputTypeConverter : AttributeConverter<CorrectionInputType, String> {
    override fun convertToDatabaseColumn(attribute: CorrectionInputType): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): CorrectionInputType =
        CorrectionInputType.fromDatabase(dbData)
}

@Converter
class MistakeSeverityConverter : AttributeConverter<MistakeSeverity, String> {
    override fun convertToDatabaseColumn(attribute: MistakeSeverity): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): MistakeSeverity = MistakeSeverity.fromDatabase(dbData)
}

@Converter
class QuizStatusConverter : AttributeConverter<QuizStatus, String> {
    override fun convertToDatabaseColumn(attribute: QuizStatus): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): QuizStatus = QuizStatus.fromDatabase(dbData)
}

@Converter
class QuizRejectionReasonConverter : AttributeConverter<QuizRejectionReason?, String?> {
    override fun convertToDatabaseColumn(attribute: QuizRejectionReason?): String? = attribute?.databaseValue

    override fun convertToEntityAttribute(dbData: String?): QuizRejectionReason? =
        dbData?.let(QuizRejectionReason::fromDatabase)
}

@Converter
class QuizSourceConverter : AttributeConverter<QuizSource, String> {
    override fun convertToDatabaseColumn(attribute: QuizSource): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): QuizSource = QuizSource.fromDatabase(dbData)
}

@Converter
class QuizTypeConverter : AttributeConverter<QuizType, String> {
    override fun convertToDatabaseColumn(attribute: QuizType): String = attribute.databaseValue

    override fun convertToEntityAttribute(dbData: String): QuizType = QuizType.fromDatabase(dbData)
}
