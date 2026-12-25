package io.github.dobbylee.cherryk.infrastructure.provider.openai

import io.github.dobbylee.cherryk.application.correction.CorrectionMistake
import io.github.dobbylee.cherryk.application.correction.CorrectionProvider
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderInput
import io.github.dobbylee.cherryk.application.correction.CorrectionResult
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.web.client.RestClient
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.readValue
import java.time.Duration

class OpenAiCorrectionProvider internal constructor(
    private val restClient: RestClient,
    private val properties: OpenAiCorrectionProperties,
    private val objectMapper: ObjectMapper,
    meterRegistry: MeterRegistry,
    private val retryWaiter: (Duration) -> Unit = ::waitBeforeRetry,
) : CorrectionProvider {
    private val transport =
        OpenAiResponsesTransport(
            restClient = restClient,
            model = properties.model,
            operation = "correction",
            meterRegistry = meterRegistry,
        )

    override fun correct(input: CorrectionProviderInput): CorrectionResult {
        requireConfigured()
        val request =
            mutableMapOf<String, Any>(
                "model" to properties.model,
                "instructions" to CORRECTION_INSTRUCTIONS,
                "input" to
                    objectMapper.writeValueAsString(
                        OpenAiCorrectionInput(
                            text = input.text,
                            level = input.level.databaseValue,
                        ),
                    ),
                "store" to false,
                "text" to OpenAiText(format = OpenAiCorrectionSchema.format),
            )
        properties.reasoningEffort
            .takeIf(String::isNotBlank)
            ?.let { request["reasoning"] = OpenAiReasoning(it) }

        repeat(properties.maxAttempts) { attempt ->
            try {
                return execute(request)
            } catch (exception: CorrectionProviderException) {
                if (!exception.retryable || attempt == properties.maxAttempts - 1) {
                    throw exception
                }
                retryWaiter(properties.retryDelay)
            }
        }
        error("OpenAI correction retry loop completed unexpectedly.")
    }

    private fun execute(request: Map<String, Any>): CorrectionResult {
        val outputText =
            try {
                transport.execute(properties.apiKey, request)
            } catch (failure: OpenAiResponseFailure) {
                throw failure.toCorrectionProviderException()
            }

        return parseOutput(outputText)
    }

    private fun parseOutput(outputText: String): CorrectionResult {
        val output =
            try {
                objectMapper.readValue<OpenAiCorrectionOutput>(outputText)
            } catch (exception: RuntimeException) {
                throw CorrectionProviderException(
                    code = "invalid_response",
                    message = "OpenAI correction output was not valid JSON.",
                )
            }

        return try {
            CorrectionResult(
                correctedText = output.correctedText,
                explanationEn = output.explanationEn,
                mistakes =
                    output.mistakes.map { mistake ->
                        CorrectionMistake(
                            detailTag = DetailTag.fromDatabase(mistake.detailTag),
                            errorPattern = ErrorPattern.fromDatabase(mistake.errorPattern),
                            originalPart = mistake.originalPart,
                            correctedPart = mistake.correctedPart,
                            explanationEn = mistake.explanationEn,
                            severity = MistakeSeverity.fromDatabase(mistake.severity),
                        )
                    },
            )
        } catch (exception: IllegalArgumentException) {
            throw CorrectionProviderException(
                code = "invalid_response",
                message = "OpenAI correction output did not match the required schema.",
            )
        }
    }

    private fun requireConfigured() {
        if (properties.apiKey.isBlank() || properties.model.isBlank()) {
            throw CorrectionProviderException(
                code = "not_configured",
                message = "OpenAI correction is not configured.",
            )
        }
    }

}

private data class OpenAiCorrectionInput(
    val text: String,
    val level: String,
    val correctionStyle: String = "minimal",
)

private data class OpenAiCorrectionOutput(
    val correctedText: String,
    val explanationEn: String,
    val mistakes: List<OpenAiCorrectionMistake>,
)

private data class OpenAiCorrectionMistake(
    val detailTag: String,
    val errorPattern: String,
    val originalPart: String,
    val correctedPart: String,
    val explanationEn: String,
    val severity: String,
)

private object OpenAiCorrectionSchema {
    private val mistakeSchema: Map<String, Any> =
        mapOf(
            "type" to "object",
            "additionalProperties" to false,
            "required" to
                listOf(
                    "detailTag",
                    "errorPattern",
                    "originalPart",
                    "correctedPart",
                    "explanationEn",
                    "severity",
                ),
            "properties" to
                mapOf(
                    "detailTag" to
                        mapOf(
                            "type" to "string",
                            "enum" to DetailTag.entries.map(DetailTag::databaseValue),
                        ),
                    "errorPattern" to
                        mapOf(
                            "type" to "string",
                            "enum" to ErrorPattern.entries.map(ErrorPattern::databaseValue),
                        ),
                    "originalPart" to mapOf("type" to "string"),
                    "correctedPart" to mapOf("type" to "string"),
                    "explanationEn" to mapOf("type" to "string"),
                    "severity" to
                        mapOf(
                            "type" to "string",
                            "enum" to MistakeSeverity.entries.map(MistakeSeverity::databaseValue),
                        ),
                ),
        )

    private val outputSchema: Map<String, Any> =
        mapOf(
            "type" to "object",
            "additionalProperties" to false,
            "required" to listOf("correctedText", "explanationEn", "mistakes"),
            "properties" to
                mapOf(
                    "correctedText" to mapOf("type" to "string"),
                    "explanationEn" to mapOf("type" to "string"),
                    "mistakes" to
                        mapOf(
                            "type" to "array",
                            "items" to mistakeSchema,
                        ),
                ),
        )

    val format: Map<String, Any> =
        mapOf(
            "type" to "json_schema",
            "name" to "korean_correction",
            "strict" to true,
            "schema" to outputSchema,
        )
}

private fun waitBeforeRetry(delay: Duration) {
    waitBeforeOpenAiRetry(delay) {
        CorrectionProviderException(
            code = "request_failed",
            message = "OpenAI correction retry was interrupted.",
        )
    }
}

private fun OpenAiResponseFailure.toCorrectionProviderException(): CorrectionProviderException =
    when (kind) {
        OpenAiResponseFailureKind.HTTP_STATUS ->
            CorrectionProviderException(
                code = "request_failed",
                message = "OpenAI correction request failed with status $statusCode.",
                retryable = requireNotNull(statusCode) in 500..599 || statusCode == 429,
            )
        OpenAiResponseFailureKind.TIMEOUT ->
            CorrectionProviderException(
                code = "timeout",
                message = "OpenAI correction request timed out.",
            )
        OpenAiResponseFailureKind.REQUEST_FAILED ->
            CorrectionProviderException(
                code = "request_failed",
                message = "OpenAI correction request could not be completed.",
                retryable = true,
            )
        OpenAiResponseFailureKind.INVALID_RESPONSE ->
            CorrectionProviderException(
                code = "invalid_response",
                message = "OpenAI correction response could not be parsed.",
            )
        OpenAiResponseFailureKind.INCOMPLETE ->
            CorrectionProviderException(
                code = "invalid_response",
                message = "OpenAI correction response did not include completed output text.",
            )
        OpenAiResponseFailureKind.REFUSAL ->
            CorrectionProviderException(
                code = "invalid_response",
                message = "OpenAI correction request was refused.",
            )
    }

private val DetailTag.definition: String
    get() =
        when (this) {
            DetailTag.PARTICLE_SUBJECT -> "subject particles 이/가, 께서"
            DetailTag.PARTICLE_TOPIC -> "topic particles 은/는"
            DetailTag.PARTICLE_OBJECT -> "object particles 을/를"
            DetailTag.PARTICLE_LOCATION -> "place, direction, time, and recipient particles 에, 에서, (으)로, 에게, 한테, 께"
            DetailTag.PARTICLE_OTHER -> "any other particle, such as 도, 만, 의, 와/과, 하고, 부터, 까지"
            DetailTag.ENDING_TENSE -> "tense and future forms 았/었, 겠, (으)ㄹ 것이다"
            DetailTag.ENDING_CONNECTIVE -> "clause connectors -고, -아서, -(으)니까, and links to auxiliary verbs"
            DetailTag.ENDING_FINAL -> "the form of the sentence-final ending or the sentence type"
            DetailTag.ENDING_ADNOMINAL -> "endings before a noun: -는, -(으)ㄴ, -(으)ㄹ"
            DetailTag.CONJUGATION_FORM -> "how a stem joins an ending, irregular verbs, and passive or causative forms"
            DetailTag.WORD_MEANING -> "a word with the wrong meaning, or a missing content word"
            DetailTag.WORD_COLLOCATION -> "words that are not used together"
            DetailTag.SPELLING -> "misspelled words"
            DetailTag.SPACING -> "spaces between words"
            DetailTag.WORD_ORDER -> "word order, including the position of 안/못"
            DetailTag.HONORIFIC_SUBJECT -> "subject honorific -(으)시- and honorific words"
            DetailTag.SPEECH_LEVEL -> "mixed speech levels: 해요체, 합쇼체, 해체"
            DetailTag.NATURALNESS -> "grammatical but unnatural expressions"
        }

private val CORRECTION_INSTRUCTIONS =
    listOf(
        "You correct Korean learner writing.",
        "Preserve meaning and make the smallest correction that fixes real errors.",
        "Do not over-correct natural casual Korean.",
        "Preserve line breaks and paragraph breaks. Do not treat layout-only line-break changes as mistakes.",
        "correctedText must be Korean and must never be an English translation.",
        "Each mistake must describe a real change: originalPart and correctedPart must differ and must match the relevant source and corrected text exactly.",
        "Return English explanations.",
        "For each mistake, detailTag names what is wrong and errorPattern names how it is wrong in the learner's text.",
        "errorPattern: omission = a required form is missing; addition = an unnecessary form is present;",
        "substitution = a different valid form was used; misformation = the right item was intended but its form is wrong.",
        "Classify a missing or extra particle under that particle's tag, never under word_meaning.",
        "Use spacing only when the two parts are identical after removing whitespace. Use spelling for misspelled words.",
        "Use conjugation_form when stem and ending are joined incorrectly; use ending_* when the wrong ending was chosen.",
        "Use naturalness only when the original is grammatical. Prefer the most specific tag. One mistake has exactly one detailTag.",
        "detailTag values:",
        DetailTag.entries.joinToString("\n") { "- ${it.databaseValue}: ${it.definition}" },
    ).joinToString("\n")
