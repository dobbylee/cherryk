package io.github.dobbylee.cherryk.application.correction

import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.learning.api.LearnerLock
import io.github.dobbylee.cherryk.learning.api.LearningActivityRecorder
import io.github.dobbylee.cherryk.learning.api.LearningActivitySource
import io.github.dobbylee.cherryk.learning.api.CorrectionTagRecorder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

data class CorrectionPersistenceInput(
    val userId: Long,
    val inputType: CorrectionInputType,
    val originalText: String,
    val output: CorrectionResult,
    val now: Instant,
)

data class PersistedCorrection(
    val correctionId: Long,
    val recommendedTags: List<GrammarTag>,
)

fun interface CorrectionRecordStore {
    fun create(input: CorrectionPersistenceInput): Long
}

interface CorrectionPersistence {
    fun persist(input: CorrectionPersistenceInput): PersistedCorrection
}

@Service
class TransactionalCorrectionPersistence(
    private val learnerLock: LearnerLock,
    private val store: CorrectionRecordStore,
    private val tagRecorder: CorrectionTagRecorder,
    private val activityRecorder: LearningActivityRecorder,
) : CorrectionPersistence {
    @Transactional
    override fun persist(input: CorrectionPersistenceInput): PersistedCorrection {
        learnerLock.lock(input.userId)
        val recommendedTags = input.output.mistakes.map(CorrectionMistake::tag).distinct()
        val correctionId = store.create(input)
        tagRecorder.recordCorrectionTags(input.userId, recommendedTags, input.now)
        activityRecorder.record(input.userId, LearningActivitySource.CORRECTION, correctionId, input.now)
        return PersistedCorrection(
            correctionId = correctionId,
            recommendedTags = recommendedTags,
        )
    }
}
