package io.github.dobbylee.cherryk.domain.grammar

import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LearningClassificationTest {
    private val fixture: ClassificationFixture =
        requireNotNull(javaClass.classLoader.getResource("learning-classification.json")) {
            "Shared learning classification fixture is missing."
        }.openStream().use { jacksonObjectMapper().readValue(it) }

    @Test
    fun `categories and detail tags match the shared TypeScript fixture`() {
        assertEquals(1, fixture.version)
        assertEquals(6, LearningCategory.entries.size)
        assertEquals(18, DetailTag.entries.size)
        assertEquals(fixture.categories, LearningCategory.entries.map(LearningCategory::databaseValue))
        assertEquals(
            fixture.detailTags.map { it.code to it.category },
            DetailTag.entries.map { it.databaseValue to it.category.databaseValue },
        )
    }

    @Test
    fun `every detail tag and pattern derives a v1 grammar tag`() {
        val patterns = listOf(null) + ErrorPattern.entries
        fixture.detailTags.forEach { expected ->
            val detailTag = DetailTag.fromDatabase(expected.code)
            patterns.forEach { pattern ->
                val expectedTag =
                    if (pattern == ErrorPattern.OMISSION) expected.tagWhenOmission else expected.tag
                assertEquals(
                    GrammarTag.fromDatabase(expectedTag),
                    legacyTag(detailTag, pattern),
                    "${expected.code} with $pattern",
                )
            }
        }
    }

    @Test
    fun `every v1 grammar tag resolves to a category without a detail tag`() {
        assertEquals(
            fixture.grammarTagCategories,
            GrammarTag.entries.associate { it.databaseValue to categoryOf(null, it).databaseValue },
        )
    }

    @Test
    fun `detail tag decides the category when present`() {
        DetailTag.entries.forEach { detailTag ->
            GrammarTag.entries.forEach { tag ->
                assertEquals(detailTag.category, categoryOf(detailTag, tag))
            }
        }
    }

    @Test
    fun `compatible accepts derived and migrated combinations only`() {
        val patterns = listOf(null) + ErrorPattern.entries
        GrammarTag.entries.forEach { tag ->
            patterns.forEach { pattern -> assertTrue(compatible(tag, null, pattern)) }
        }
        DetailTag.entries.forEach { detailTag ->
            patterns.forEach { pattern ->
                val migratedParticle =
                    detailTag.category == LearningCategory.PARTICLES && pattern == ErrorPattern.OMISSION
                val accepted = GrammarTag.entries.filter { compatible(it, detailTag, pattern) }.toSet()
                assertEquals(
                    setOfNotNull(
                        legacyTag(detailTag, pattern),
                        GrammarTag.MISSING_WORD.takeIf { migratedParticle },
                    ),
                    accepted,
                    "$detailTag with $pattern",
                )
            }
        }
        assertTrue(compatible(GrammarTag.MISSING_WORD, DetailTag.PARTICLE_OTHER, ErrorPattern.OMISSION))
        assertFalse(compatible(GrammarTag.MISSING_WORD, DetailTag.PARTICLE_OTHER, null))
        assertFalse(compatible(GrammarTag.WORD_CHOICE, DetailTag.WORD_MEANING, ErrorPattern.OMISSION))
    }
}

private data class ClassificationFixture(
    val version: Int,
    val categories: List<String>,
    val grammarTagCategories: Map<String, String>,
    val detailTags: List<DetailTagFixture>,
)

private data class DetailTagFixture(
    val code: String,
    val category: String,
    val tag: String,
    val tagWhenOmission: String,
)
