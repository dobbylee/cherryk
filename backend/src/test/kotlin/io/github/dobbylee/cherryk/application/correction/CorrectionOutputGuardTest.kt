package io.github.dobbylee.cherryk.application.correction

import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CorrectionOutputGuardTest {
    private val guard = CorrectionOutputGuard()

    @Test
    fun `preserves the original when only whitespace or line breaks changed`() {
        val result =
            guard.guard(
                originalText = "저는 학교에\n가요.",
                output =
                    CorrectionResult(
                        correctedText = "  저는   학교에 가요. ",
                        explanationEn = "The line break changed.",
                        mistakes =
                            listOf(
                                mistake(
                                    originalPart = "학교에\n가요",
                                    correctedPart = "학교에 가요",
                                ),
                            ),
                    ),
            )

        assertEquals("저는 학교에\n가요.", result.correctedText)
        assertEquals("No corrections were needed.", result.explanationEn)
        assertEquals(emptyList(), result.mistakes)
    }

    @Test
    fun `rejects an English translation of Korean input`() {
        val exception =
            assertFailsWith<CorrectionOutputException> {
                guard.guard(
                    originalText = "저는 학교에 가요.",
                    output =
                        CorrectionResult(
                            correctedText = "I go to school.",
                            explanationEn = "Translated instead of corrected.",
                            mistakes = emptyList(),
                        ),
                )
            }

        assertEquals("invalid_ai_output", exception.code)
        assertEquals("AI correction output is invalid.", exception.message)
    }

    @Test
    fun `rejects blank corrected text and explanations`() {
        listOf(
            CorrectionResult(
                correctedText = " ",
                explanationEn = "A correction explanation.",
                mistakes = emptyList(),
            ),
            CorrectionResult(
                correctedText = "저는 학교에 가요.",
                explanationEn = "\n",
                mistakes = emptyList(),
            ),
        ).forEach { output ->
            assertFailsWith<CorrectionOutputException> {
                guard.guard(
                    originalText = "저는 학교를 가요.",
                    output = output,
                )
            }
        }
    }

    @Test
    fun `allows existing Latin words but rejects newly introduced English`() {
        val allowed =
            guard.guard(
                originalText = "오늘 OpenAI를 써요.",
                output =
                    CorrectionResult(
                        correctedText = "오늘 OpenAI를 사용해요.",
                        explanationEn = "A more natural verb.",
                        mistakes = listOf(mistake("써요", "사용해요")),
                    ),
            )

        assertEquals("오늘 OpenAI를 사용해요.", allowed.correctedText)

        assertFailsWith<CorrectionOutputException> {
            guard.guard(
                originalText = "오늘 인공지능을 써요.",
                output =
                    CorrectionResult(
                        correctedText = "오늘 AI를 사용해요.",
                        explanationEn = "Introduced an English abbreviation.",
                        mistakes = emptyList(),
                    ),
            )
        }
    }

    @Test
    fun `keeps only mistakes that describe real matching changes`() {
        val valid = mistake(originalPart = "학교를", correctedPart = "학교에")
        val insertion = mistake(originalPart = "", correctedPart = "잘 ")
        val result =
            guard.guard(
                originalText = "저는 학교를 가요.",
                output =
                    CorrectionResult(
                        correctedText = "저는 학교에 잘 가요.",
                        explanationEn = "Use the destination particle.",
                        mistakes =
                            listOf(
                                valid,
                                insertion,
                                mistake("학교를", "학교에", explanationEn = " "),
                                mistake("학교를", "학교를"),
                                mistake("없는 말", "학교에"),
                                mistake("학교를", "없는 말"),
                            ),
                    ),
            )

        assertEquals(listOf(valid, insertion), result.mistakes)
    }

    @Test
    fun `replaces a classification that the two parts disprove`() {
        val cases =
            listOf(
                // Only the spaces differ.
                Case("밥을먹어요", "밥을 먹어요", DetailTag.SPELLING, ErrorPattern.MISFORMATION, DetailTag.SPACING, null),
                Case("할 수있어요", "할 수 있어요", DetailTag.SPACING, ErrorPattern.OMISSION, DetailTag.SPACING, null),
                // Called spacing, but letters differ.
                Case("됬어요", "됐어요", DetailTag.SPACING, ErrorPattern.MISFORMATION, DetailTag.SPELLING, ErrorPattern.MISFORMATION),
                // The same words in another order, counting repeated words.
                Case("먹어요 안", "안 먹어요", DetailTag.NATURALNESS, ErrorPattern.SUBSTITUTION, DetailTag.WORD_ORDER, null),
                Case("먹어요 안", "안 먹어요", DetailTag.SPACING, ErrorPattern.SUBSTITUTION, DetailTag.WORD_ORDER, null),
                Case("더 더 좋아요", "더 좋아요", DetailTag.WORD_MEANING, ErrorPattern.ADDITION, DetailTag.WORD_MEANING, ErrorPattern.ADDITION),
                Case("고기를 먹어요 안.", "고기를 안 먹어요.", DetailTag.WORD_MEANING, ErrorPattern.SUBSTITUTION, DetailTag.WORD_ORDER, null),
                Case("먹어요, 밥을!", "밥을 먹어요!", DetailTag.SPACING, ErrorPattern.SUBSTITUTION, DetailTag.WORD_ORDER, null),
                // Only punctuation differs, so neither the order nor the spaces changed.
                Case("언제 가요.", "언제 가요?", DetailTag.ENDING_FINAL, ErrorPattern.SUBSTITUTION, DetailTag.ENDING_FINAL, ErrorPattern.SUBSTITUTION),
                Case("언제 가요.", "언제 가요?", DetailTag.SPACING, ErrorPattern.SUBSTITUTION, DetailTag.SPELLING, ErrorPattern.SUBSTITUTION),
                Case(".", "?", DetailTag.SPELLING, ErrorPattern.SUBSTITUTION, DetailTag.SPELLING, ErrorPattern.SUBSTITUTION),
                Case("가요 .", "가요.", DetailTag.SPELLING, ErrorPattern.SUBSTITUTION, DetailTag.SPACING, null),
                // One side is empty.
                Case("", "는", DetailTag.PARTICLE_TOPIC, ErrorPattern.SUBSTITUTION, DetailTag.PARTICLE_TOPIC, ErrorPattern.OMISSION),
                Case(" ", "는", DetailTag.PARTICLE_TOPIC, ErrorPattern.SUBSTITUTION, DetailTag.PARTICLE_TOPIC, ErrorPattern.OMISSION),
                Case("를", "", DetailTag.PARTICLE_OBJECT, ErrorPattern.SUBSTITUTION, DetailTag.PARTICLE_OBJECT, ErrorPattern.ADDITION),
                // No pattern applies.
                Case("", "잘", DetailTag.NATURALNESS, ErrorPattern.OMISSION, DetailTag.NATURALNESS, null),
                Case("밥을", "식사를", DetailTag.NATURALNESS, ErrorPattern.SUBSTITUTION, DetailTag.NATURALNESS, null),
                Case("밥을", "식사를", DetailTag.WORD_ORDER, ErrorPattern.SUBSTITUTION, DetailTag.WORD_ORDER, null),
                // Nothing to disprove.
                Case("학교를", "학교에", DetailTag.PARTICLE_LOCATION, ErrorPattern.SUBSTITUTION, DetailTag.PARTICLE_LOCATION, ErrorPattern.SUBSTITUTION),
            )

        cases.forEach { case ->
            val input =
                mistake(case.originalPart, case.correctedPart).copy(
                    detailTag = case.detailTag,
                    errorPattern = case.errorPattern,
                )
            val result =
                guard.guard(
                    originalText = "가 ${case.originalPart} 나",
                    output =
                        CorrectionResult(
                            // A second change keeps the text from being treated as unchanged.
                            correctedText = "가 ${case.correctedPart} 다",
                            explanationEn = "Explanation.",
                            mistakes = listOf(input),
                        ),
                )

            assertEquals(
                listOf(input.copy(detailTag = case.expectedTag, errorPattern = case.expectedPattern)),
                result.mistakes,
                case.toString(),
            )
        }
    }

    private data class Case(
        val originalPart: String,
        val correctedPart: String,
        val detailTag: DetailTag,
        val errorPattern: ErrorPattern,
        val expectedTag: DetailTag,
        val expectedPattern: ErrorPattern?,
    )

    private fun mistake(
        originalPart: String,
        correctedPart: String,
        explanationEn: String = "Use the destination particle.",
    ) = CorrectionMistake(
        detailTag = DetailTag.PARTICLE_LOCATION,
        errorPattern = if (originalPart.isEmpty()) ErrorPattern.OMISSION else ErrorPattern.SUBSTITUTION,
        originalPart = originalPart,
        correctedPart = correctedPart,
        explanationEn = explanationEn,
        severity = MistakeSeverity.MINOR,
    )
}
