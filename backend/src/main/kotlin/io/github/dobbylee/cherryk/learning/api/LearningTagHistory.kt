package io.github.dobbylee.cherryk.learning.api

import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import java.time.Instant

interface CorrectionTagRecorder {
    fun recordCorrectionTags(
        userId: Long,
        tags: List<GrammarTag>,
        now: Instant,
    )

    /** Counts these tags again from the corrections that are left. The caller holds the [LearnerLock]. */
    fun recountCorrectionTags(
        userId: Long,
        tags: List<GrammarTag>,
    )
}

fun interface TopLearningTags {
    fun findTopTags(userId: Long): List<GrammarTag>
}
