package io.github.dobbylee.cherryk.domain.quiz

import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.compatible
import io.github.dobbylee.cherryk.domain.grammar.legacyTag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class QuizClassificationTest {
    private val migrated =
        QuizClassification(GrammarTag.MISSING_WORD, DetailTag.PARTICLE_OBJECT, ErrorPattern.OMISSION)

    @Test
    fun `an edit without classification fields keeps every stored combination`() {
        listOf(
            migrated,
            QuizClassification(GrammarTag.HONORIFIC, null, null),
            QuizClassification(GrammarTag.MISSING_WORD, null, ErrorPattern.OMISSION),
        ).forEach { stored -> assertEquals(stored, stored.edited()) }
    }

    @Test
    fun `the stored tag alone keeps the detail tag and pattern`() {
        assertEquals(migrated, migrated.edited(tag = GrammarTag.MISSING_WORD))
        val chosen = QuizClassification(GrammarTag.HONORIFIC, DetailTag.SPEECH_LEVEL, ErrorPattern.SUBSTITUTION)
        assertEquals(chosen, chosen.edited(tag = GrammarTag.HONORIFIC))
    }

    @Test
    fun `a tag alone classifies a new quiz and a changed draft by the V13 rules`() {
        val expected =
            mapOf(
                GrammarTag.PARTICLE_SUBJECT to DetailTag.PARTICLE_SUBJECT,
                GrammarTag.PARTICLE_TOPIC to DetailTag.PARTICLE_TOPIC,
                GrammarTag.PARTICLE_OBJECT to DetailTag.PARTICLE_OBJECT,
                GrammarTag.PARTICLE_LOCATION to DetailTag.PARTICLE_LOCATION,
                GrammarTag.VERB_CONJUGATION to null,
                GrammarTag.HONORIFIC to null,
                GrammarTag.SPACING to DetailTag.SPACING,
                GrammarTag.WORD_CHOICE to null,
                GrammarTag.SENTENCE_ORDER to DetailTag.WORD_ORDER,
                GrammarTag.MISSING_WORD to null,
                GrammarTag.UNNATURAL to DetailTag.NATURALNESS,
            )
        assertEquals(GrammarTag.entries.toSet(), expected.keys)
        expected.forEach { (tag, detailTag) ->
            val pattern = ErrorPattern.OMISSION.takeIf { tag == GrammarTag.MISSING_WORD }
            val classification = QuizClassification(tag, detailTag, pattern)
            assertEquals(classification, classifyNewQuiz(QuizType.GRAMMAR, tag, null, null))
            val other =
                if (tag == GrammarTag.SPACING) {
                    migrated
                } else {
                    QuizClassification(GrammarTag.SPACING, DetailTag.SPACING, null)
                }
            if (tag != other.tag) {
                assertEquals(classification, other.edited(tag = tag))
            }
        }
    }

    @Test
    fun `naming the stored detail tag or pattern does not derive the tag again`() {
        assertEquals(migrated, migrated.edited(detailTag = DetailTag.PARTICLE_OBJECT))
        assertEquals(migrated, migrated.edited(errorPattern = ErrorPattern.OMISSION))
        assertEquals(
            migrated,
            migrated.edited(detailTag = DetailTag.PARTICLE_OBJECT, errorPattern = ErrorPattern.OMISSION),
        )
        val spacing = QuizClassification(GrammarTag.SPACING, DetailTag.SPACING, null)
        assertEquals(spacing, spacing.edited(errorPattern = ErrorPattern.ADDITION))
    }

    @Test
    fun `every detail tag and pattern derives the v1 tag for new and changed quizzes`() {
        DetailTag.entries.forEach { detailTag ->
            (listOf(null) + ErrorPattern.entries).forEach { pattern ->
                val storedPattern = pattern.takeIf { detailTag !in TAGS_WITHOUT_PATTERN }
                val expected =
                    QuizClassification(legacyTag(detailTag, storedPattern), detailTag, storedPattern)
                assertEquals(expected, classifyNewQuiz(QuizType.GRAMMAR, null, detailTag, pattern))
                val unclassified = QuizClassification(GrammarTag.VERB_CONJUGATION, null, null)
                assertEquals(expected, unclassified.edited(detailTag = detailTag, errorPattern = pattern))
            }
        }
    }

    @Test
    fun `a changed detail tag or pattern keeps the other stored value`() {
        assertEquals(
            QuizClassification(GrammarTag.PARTICLE_TOPIC, DetailTag.PARTICLE_TOPIC, ErrorPattern.OMISSION),
            migrated.edited(detailTag = DetailTag.PARTICLE_TOPIC),
        )
        assertEquals(
            QuizClassification(GrammarTag.PARTICLE_OBJECT, DetailTag.PARTICLE_OBJECT, ErrorPattern.ADDITION),
            migrated.edited(errorPattern = ErrorPattern.ADDITION),
        )
        assertEquals(
            QuizClassification(GrammarTag.SPACING, DetailTag.SPACING, null),
            migrated.edited(detailTag = DetailTag.SPACING),
        )
        val missingWord = classifyNewQuiz(QuizType.GRAMMAR, GrammarTag.MISSING_WORD, null, null)
        assertEquals(
            QuizClassification(GrammarTag.MISSING_WORD, DetailTag.WORD_COLLOCATION, ErrorPattern.OMISSION),
            missingWord.edited(detailTag = DetailTag.WORD_COLLOCATION),
        )
    }

    @Test
    fun `a pattern without a detail tag is refused`() {
        ErrorPattern.entries.forEach { pattern ->
            assertInvalid { classifyNewQuiz(QuizType.GRAMMAR, GrammarTag.PARTICLE_OBJECT, null, pattern) }
            assertInvalid {
                QuizClassification(GrammarTag.MISSING_WORD, null, ErrorPattern.OMISSION).edited(errorPattern = pattern)
            }
        }
        assertInvalid { classifyNewQuiz(QuizType.GRAMMAR, null, null, null) }
    }

    @Test
    fun `a tag sent with a detail tag must be compatible with the result`() {
        assertInvalid {
            classifyNewQuiz(QuizType.GRAMMAR, GrammarTag.SPACING, DetailTag.WORD_MEANING, null)
        }
        assertInvalid {
            classifyNewQuiz(QuizType.GRAMMAR, GrammarTag.MISSING_WORD, DetailTag.WORD_MEANING, null)
        }
        assertInvalid { migrated.edited(tag = GrammarTag.HONORIFIC, detailTag = DetailTag.PARTICLE_TOPIC) }
        assertInvalid { migrated.edited(tag = GrammarTag.HONORIFIC, detailTag = DetailTag.PARTICLE_OBJECT) }
        assertEquals(
            QuizClassification(GrammarTag.PARTICLE_TOPIC, DetailTag.PARTICLE_TOPIC, ErrorPattern.OMISSION),
            migrated.edited(tag = GrammarTag.MISSING_WORD, detailTag = DetailTag.PARTICLE_TOPIC),
        )
    }

    @Test
    fun `vocabulary always tests word meaning`() {
        val vocabulary = QuizClassification(GrammarTag.WORD_CHOICE, DetailTag.WORD_MEANING, null)
        assertEquals(vocabulary, classifyNewQuiz(QuizType.VOCABULARY, GrammarTag.WORD_CHOICE, null, null))
        assertEquals(vocabulary, classifyNewQuiz(QuizType.VOCABULARY, null, DetailTag.WORD_MEANING, null))
        (DetailTag.entries - DetailTag.WORD_MEANING).forEach { detailTag ->
            assertInvalid { classifyNewQuiz(QuizType.VOCABULARY, null, detailTag, null) }
            assertInvalid { vocabulary.edit(QuizType.VOCABULARY, null, detailTag, null) }
        }
        (GrammarTag.entries - GrammarTag.WORD_CHOICE).forEach { tag ->
            assertInvalid { classifyNewQuiz(QuizType.VOCABULARY, tag, null, null) }
            assertInvalid { vocabulary.edit(QuizType.VOCABULARY, tag, null, null) }
        }
        assertInvalid {
            vocabulary.edit(QuizType.VOCABULARY, null, null, ErrorPattern.OMISSION)
        }
    }

    @Test
    fun `filling an approved quiz keeps its tag category and stored pattern`() {
        val verb = QuizClassification(GrammarTag.VERB_CONJUGATION, null, null)
        assertEquals(
            verb.copy(detailTag = DetailTag.ENDING_TENSE, errorPattern = ErrorPattern.SUBSTITUTION),
            verb.filled(DetailTag.ENDING_TENSE, ErrorPattern.SUBSTITUTION),
        )
        assertEquals(
            verb.copy(detailTag = DetailTag.CONJUGATION_FORM),
            verb.filled(DetailTag.CONJUGATION_FORM, storedCategory = null),
        )
        assertInvalid { verb.filled(DetailTag.WORD_MEANING) }
        assertInvalid { verb.filled(DetailTag.WORD_MEANING, storedCategory = null) }

        val missingWord = QuizClassification(GrammarTag.MISSING_WORD, null, ErrorPattern.OMISSION)
        val wordChoice = LearningCategory.WORD_CHOICE
        assertEquals(
            missingWord.copy(detailTag = DetailTag.WORD_MEANING),
            missingWord.filled(DetailTag.WORD_MEANING, storedCategory = wordChoice),
        )
        assertInvalid {
            missingWord.filled(DetailTag.WORD_MEANING, ErrorPattern.SUBSTITUTION, wordChoice)
        }
        // Without a stored pattern, omission is the only one that fits missing_word.
        val unmappedMissingWord = missingWord.copy(errorPattern = null)
        assertInvalid { unmappedMissingWord.filled(DetailTag.WORD_MEANING, storedCategory = null) }
        assertEquals(
            missingWord.copy(detailTag = DetailTag.WORD_MEANING),
            unmappedMissingWord.filled(DetailTag.WORD_MEANING, ErrorPattern.OMISSION, storedCategory = null),
        )

        val honorific = QuizClassification(GrammarTag.HONORIFIC, null, null)
        assertInvalid { honorific.filled(DetailTag.NATURALNESS, storedCategory = LearningCategory.POLITENESS_STYLE) }
        // The previous image changed this tag after V13, so no detail tag can fit both values.
        val mismatched = QuizClassification(GrammarTag.SPACING, null, null)
        DetailTag.entries.forEach { detailTag -> assertInvalid { mismatched.filled(detailTag) } }
    }

    @Test
    fun `filled values are always a compatible combination`() {
        GrammarTag.entries.forEach { tag ->
            DetailTag.entries.forEach { detailTag ->
                (listOf(null) + ErrorPattern.entries).forEach { pattern ->
                    val result =
                        runCatching {
                            QuizClassification(tag, null, null)
                                .fillDetailTag(QuizType.GRAMMAR, null, detailTag, pattern)
                        }.getOrNull() ?: return@forEach
                    assertEquals(tag, result.tag)
                    assertEquals(true, compatible(tag, result.detailTag, result.errorPattern))
                }
            }
        }
    }

    private fun QuizClassification.edited(
        tag: GrammarTag? = null,
        detailTag: DetailTag? = null,
        errorPattern: ErrorPattern? = null,
    ) = edit(QuizType.GRAMMAR, tag, detailTag, errorPattern)

    private fun QuizClassification.filled(
        detailTag: DetailTag,
        errorPattern: ErrorPattern? = null,
        storedCategory: LearningCategory? = LearningCategory.VERB_ENDINGS,
    ) = fillDetailTag(QuizType.GRAMMAR, storedCategory, detailTag, errorPattern)

    private fun assertInvalid(block: () -> Unit) {
        assertFailsWith<InvalidQuizClassificationException> { block() }
    }

    private companion object {
        val TAGS_WITHOUT_PATTERN = setOf(DetailTag.SPACING, DetailTag.WORD_ORDER, DetailTag.NATURALNESS)
    }
}
