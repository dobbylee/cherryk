package io.github.dobbylee.cherryk.learning

import io.github.dobbylee.cherryk.learning.domain.SkillState
import io.github.dobbylee.cherryk.learning.domain.SkillState.IMPROVING
import io.github.dobbylee.cherryk.learning.domain.SkillState.NEEDS_WORK
import io.github.dobbylee.cherryk.learning.domain.SkillState.NOT_ENOUGH_DATA
import io.github.dobbylee.cherryk.learning.domain.SkillState.STRONG
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class LearningSkillTest {
    @Test
    fun `the state follows the share of correct results at every boundary`() {
        mapOf(
            (0 to 0) to NOT_ENOUGH_DATA,
            (2 to 2) to NOT_ENOUGH_DATA,
            (3 to 3) to IMPROVING,
            (4 to 4) to IMPROVING,
            (4 to 2) to IMPROVING,
            (3 to 1) to NEEDS_WORK,
            (5 to 4) to STRONG,
            (5 to 3) to IMPROVING,
            (5 to 2) to NEEDS_WORK,
            (9 to 7) to IMPROVING,
            (9 to 8) to STRONG,
            (9 to 4) to NEEDS_WORK,
            (10 to 8) to STRONG,
            (10 to 7) to IMPROVING,
            (10 to 5) to IMPROVING,
            (10 to 4) to NEEDS_WORK,
            (10 to 0) to NEEDS_WORK,
        ).forEach { (counts, expected) ->
            assertEquals(expected, SkillState.of(counts.first, counts.second), counts.toString())
        }
    }
}
