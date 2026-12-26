package io.github.dobbylee.cherryk.application.correction

import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import io.github.dobbylee.cherryk.domain.paging.CursorPage
import io.github.dobbylee.cherryk.learning.api.CorrectionTagRecorder
import io.github.dobbylee.cherryk.learning.api.LearnerLock
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

data class CorrectionSummary(
    val id: Long,
    val inputType: CorrectionInputType,
    val preview: String,
    val mistakeCount: Int,
    val categories: List<LearningCategory>,
    val createdAt: Instant,
)

/** The columns allow NULL for the parts and the explanations, so older rows may lack them. */
data class SavedMistake(
    val category: LearningCategory,
    val originalPart: String?,
    val correctedPart: String?,
    val explanationEn: String?,
    val severity: MistakeSeverity,
)

data class SavedCorrection(
    val id: Long,
    val inputType: CorrectionInputType,
    val originalText: String,
    val correctedText: String,
    val explanationEn: String?,
    val mistakes: List<SavedMistake>,
    val createdAt: Instant,
)

/** Every call answers for the corrections of [userId] only. */
interface CorrectionHistoryStore {
    fun findPage(
        userId: Long,
        after: CreatedAtCursor?,
        limit: Int,
    ): List<CorrectionSummary>

    fun find(
        userId: Long,
        correctionId: Long,
    ): SavedCorrection?

    fun findTags(
        userId: Long,
        correctionId: Long,
    ): List<GrammarTag>

    /** Also deletes its mistakes and learning activity. False when there is no such correction. */
    fun delete(
        userId: Long,
        correctionId: Long,
    ): Boolean
}

@Service
class CorrectionHistoryService(
    private val store: CorrectionHistoryStore,
    private val learnerLock: LearnerLock,
    private val tagRecorder: CorrectionTagRecorder,
) {
    @Transactional(readOnly = true)
    fun findPage(
        userId: Long,
        after: CreatedAtCursor?,
        limit: Int,
    ): CursorPage<CorrectionSummary> =
        CursorPage.of(limit, { CreatedAtCursor(it.createdAt, it.id) }) { store.findPage(userId, after, it) }

    @Transactional(readOnly = true)
    fun find(
        userId: Long,
        correctionId: Long,
    ): SavedCorrection? = store.find(userId, correctionId)

    /** AI usage is not given back, or deleting would be a way around the daily limit. */
    @Transactional
    fun delete(
        userId: Long,
        correctionId: Long,
    ): Boolean {
        learnerLock.lock(userId)
        val tags = store.findTags(userId, correctionId)
        if (!store.delete(userId, correctionId)) {
            return false
        }
        tagRecorder.recountCorrectionTags(userId, tags)
        return true
    }
}
