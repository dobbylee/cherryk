package io.github.dobbylee.cherryk.presentation.quiz

import com.fasterxml.jackson.annotation.JsonInclude
import io.github.dobbylee.cherryk.application.quiz.AdminQuizDraft
import io.github.dobbylee.cherryk.application.quiz.AdminQuizTagCount
import io.github.dobbylee.cherryk.application.quiz.QuizClassificationResult
import io.github.dobbylee.cherryk.application.quiz.QuizCommandResult
import io.github.dobbylee.cherryk.application.quiz.UnclassifiedQuiz
import io.github.dobbylee.cherryk.application.quiz.UnclassifiedQuizPage
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent

data class AdminQuizDraftGenerationResponse(
    val drafts: List<AdminQuizDraftResponse>,
)

data class AdminQuizTagCountsResponse(
    val tagCounts: List<AdminQuizTagCountResponse>,
)

data class AdminQuizTagCountResponse(
    val tag: String,
    val totalCount: Long,
    val approvedCount: Long,
    val draftCount: Long,
) {
    companion object {
        fun from(count: AdminQuizTagCount) =
            AdminQuizTagCountResponse(
                tag = count.tag.databaseValue,
                totalCount = count.totalCount,
                approvedCount = count.approvedCount,
                draftCount = count.draftCount,
            )
    }
}

data class AdminQuizDraftResponse(
    val id: String,
    val quizType: String,
    val tag: String,
    val difficulty: String,
    val questionEn: String,
    val sentenceKo: String?,
    val choices: List<AdminQuizDraftChoiceResponse>,
    val answerExplanationEn: String,
    // Omitted, not null, when unknown: the client contract has optional fields.
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val detailTag: String? = null,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val errorPattern: String? = null,
) {
    companion object {
        fun from(draft: AdminQuizDraft) =
            AdminQuizDraftResponse(
                id = draft.id.toString(),
                quizType = draft.content.quizType.databaseValue,
                tag = draft.content.tag.databaseValue,
                difficulty = draft.content.difficulty.databaseValue,
                questionEn = draft.content.questionEn,
                sentenceKo = draft.content.sentenceKo,
                choices =
                    draft.content.choices
                        .sortedBy(QuizChoiceContent::sortOrder)
                        .map(AdminQuizDraftChoiceResponse::from),
                answerExplanationEn = draft.content.answerExplanationEn,
                detailTag = draft.content.detailTag?.databaseValue,
                errorPattern = draft.content.errorPattern?.databaseValue,
            )
    }
}

data class AdminQuizDraftChoiceResponse(
    val text: String,
    val isCorrect: Boolean,
) {
    companion object {
        fun from(choice: QuizChoiceContent) =
            AdminQuizDraftChoiceResponse(
                text = choice.text,
                isCorrect = choice.correct,
            )
    }
}

data class AdminQuizUpdateResponse(
    val quiz: AdminQuizStatusResponse,
)

data class AdminQuizStatusResponse(
    val id: String,
    val status: String,
) {
    companion object {
        fun from(result: QuizCommandResult.Success) =
            AdminQuizStatusResponse(
                id = result.quizId.toString(),
                status = result.status.databaseValue,
            )
    }
}

data class AdminQuizDeleteResponse(
    val deletedQuizId: String,
)

data class AdminUnclassifiedQuizzesResponse(
    val quizzes: List<AdminUnclassifiedQuizResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(page: UnclassifiedQuizPage) =
            AdminUnclassifiedQuizzesResponse(
                quizzes = page.quizzes.map(AdminUnclassifiedQuizResponse::from),
                nextCursor = page.nextCursor?.encode(),
            )
    }
}

data class AdminUnclassifiedQuizResponse(
    val id: String,
    val quizType: String,
    val tag: String,
    val category: String,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val errorPattern: String?,
    val difficulty: String,
    val questionEn: String,
    val sentenceKo: String?,
    val choices: List<AdminQuizDraftChoiceResponse>,
    val answerExplanationEn: String,
) {
    companion object {
        fun from(quiz: UnclassifiedQuiz) =
            AdminUnclassifiedQuizResponse(
                id = quiz.id.toString(),
                quizType = quiz.quizType.databaseValue,
                tag = quiz.tag.databaseValue,
                category = quiz.category.databaseValue,
                errorPattern = quiz.errorPattern?.databaseValue,
                difficulty = quiz.difficulty.databaseValue,
                questionEn = quiz.questionEn,
                sentenceKo = quiz.sentenceKo,
                choices = quiz.choices.map(AdminQuizDraftChoiceResponse::from),
                answerExplanationEn = quiz.answerExplanationEn,
            )
    }
}

data class AdminQuizClassificationResponse(
    val quiz: AdminQuizClassificationResultResponse,
)

data class AdminQuizClassificationResultResponse(
    val id: String,
    val category: String,
    val detailTag: String,
    @field:JsonInclude(JsonInclude.Include.NON_NULL)
    val errorPattern: String?,
) {
    companion object {
        fun from(result: QuizClassificationResult.Success) =
            AdminQuizClassificationResultResponse(
                id = result.quizId.toString(),
                category = result.category.databaseValue,
                detailTag = result.detailTag.databaseValue,
                errorPattern = result.errorPattern?.databaseValue,
            )
    }
}
