package io.github.dobbylee.cherryk.presentation.correction

import io.github.dobbylee.cherryk.application.correction.CorrectionMistake
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CorrectionContractTest {
    private val objectMapper = jacksonObjectMapper()
    private val fixtures =
        ClassPathResource("api-v1.json").inputStream.use(objectMapper::readTree)

    @Test
    fun `correction request matches the shared TypeScript contract fixture`() {
        val actual: JsonNode =
            objectMapper.valueToTree(
                CorrectionCreateRequest(
                    text = "저는 학교에 공부했어요.",
                    inputType = "text",
                    level = "beginner",
                    correctionStyle = "minimal",
                ),
            )

        assertEquals(fixtures.get("correctionRequest"), actual)
    }

    @Test
    fun `correction response matches the shared TypeScript contract fixture`() {
        val actual: JsonNode =
            objectMapper.valueToTree(
                CorrectionResponse(
                    correctionId = "2001",
                    originalText = "저는 학교에 공부했어요.",
                    correctedText = "저는 학교에서 공부했어요.",
                    explanationEn = "Use 에서 for the place where an action happens.",
                    mistakes =
                        listOf(
                            CorrectionMistakeResponse(
                                tag = "particle_location",
                                category = "particles",
                                originalPart = "학교에",
                                correctedPart = "학교에서",
                                explanationEn = "The action 공부했어요 happens at school.",
                                severity = "minor",
                            ),
                        ),
                    recommendedTags = listOf("particle_location"),
                ),
            )

        assertEquals(fixtures.get("correctionResponse"), actual)
    }

    @Test
    fun `every classification maps to a v1 tag and category without the internal fields`() {
        val publicFields =
            fixtures.get("correctionResponse").get("mistakes").get(0).propertyNames().toSet()
        val tags = GrammarTag.entries.map(GrammarTag::databaseValue)
        val categories = LearningCategory.entries.map(LearningCategory::databaseValue)

        DetailTag.entries.forEach { detailTag ->
            (ErrorPattern.entries + null).forEach { errorPattern ->
                val actual: JsonNode =
                    objectMapper.valueToTree(
                        CorrectionMistakeResponse.from(
                            CorrectionMistake(
                                detailTag = detailTag,
                                errorPattern = errorPattern,
                                originalPart = "원문",
                                correctedPart = "교정",
                                explanationEn = "Explanation.",
                                severity = MistakeSeverity.MINOR,
                            ),
                        ),
                    )

                assertEquals(publicFields, actual.propertyNames().toSet())
                assertTrue(actual.get("tag").stringValue() in tags)
                assertTrue(actual.get("category").stringValue() in categories)
            }
        }
    }
}
