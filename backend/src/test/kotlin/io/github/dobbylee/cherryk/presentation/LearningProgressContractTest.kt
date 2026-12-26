package io.github.dobbylee.cherryk.presentation

import io.github.dobbylee.cherryk.application.correction.CorrectionSummary
import io.github.dobbylee.cherryk.application.correction.SavedCorrection
import io.github.dobbylee.cherryk.application.correction.SavedMistake
import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import io.github.dobbylee.cherryk.domain.paging.CursorPage
import io.github.dobbylee.cherryk.learning.application.ActiveDay
import io.github.dobbylee.cherryk.learning.application.ActivityYear
import io.github.dobbylee.cherryk.learning.application.LearnerMistake
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import io.github.dobbylee.cherryk.learning.presentation.LearningCalendarResponse
import io.github.dobbylee.cherryk.learning.presentation.LearningMistakesResponse
import io.github.dobbylee.cherryk.learning.presentation.LearningSkillsResponse
import io.github.dobbylee.cherryk.presentation.correction.CorrectionDetailResponse
import io.github.dobbylee.cherryk.presentation.correction.CorrectionHistoryResponse
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals

class LearningProgressContractTest {
    private val mapper = jacksonObjectMapper()
    private val fixtures = ClassPathResource("learning-progress.json").inputStream.use(mapper::readTree)
    private val at = Instant.parse("2026-12-26T08:43:51.953021Z")

    @Test
    fun `responses match the shared TypeScript contract fixtures`() {
        val older = Instant.parse("2026-12-25T08:43:51Z")
        val particles = LearningCategory.PARTICLES
        assertMatches(
            "learningSkillsResponse",
            LearningSkillsResponse.from(
                LearningCategory.entries.map { if (it == particles) LearningSkill(it, 3, 2, 1, at) else LearningSkill(it) },
            ),
        )
        assertMatches(
            "learningMistakesResponse",
            LearningMistakesResponse.from(
                CursorPage(
                    listOf(
                        LearnerMistake(
                            7002, 2001, particles, "학교에", "학교에서",
                            "The action 공부했어요 happens at school.", MistakeSeverity.MINOR, at,
                        ),
                        LearnerMistake(7001, 2000, particles, null, null, null, MistakeSeverity.MAJOR, older),
                    ),
                    CreatedAtCursor(older, 7001),
                ),
            ),
        )
        assertMatches(
            "learningCalendarResponse",
            LearningCalendarResponse.from(
                ActivityYear(
                    "Asia/Seoul",
                    LocalDate.parse("2025-12-21"),
                    LocalDate.parse("2026-12-26"),
                    listOf(ActiveDay(LocalDate.parse("2026-12-24"), 1), ActiveDay(LocalDate.parse("2026-12-26"), 3)),
                ),
            ),
        )
        assertMatches(
            "correctionHistoryResponse",
            CorrectionHistoryResponse.from(
                CursorPage(
                    listOf(
                        CorrectionSummary(
                            2001, CorrectionInputType.TEXT, "저는 학교에 공부했어요.", 2,
                            listOf(particles, LearningCategory.SPELLING_SPACING), at,
                        ),
                    ),
                    null,
                ),
            ),
        )
        assertMatches(
            "correctionDetailResponse",
            CorrectionDetailResponse.from(
                SavedCorrection(
                    2001, CorrectionInputType.IMAGE_OCR, "저는 학교에 공부했어요.", "저는 학교에서 공부했어요.", null,
                    listOf(SavedMistake(particles, "학교에", "학교에서", null, MistakeSeverity.MINOR)), at,
                ),
            ),
        )
    }

    private fun assertMatches(
        name: String,
        response: Any,
    ) = assertEquals<JsonNode>(fixtures[name], mapper.valueToTree(response))
}
