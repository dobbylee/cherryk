package io.github.dobbylee.cherryk.infrastructure.provider.openai

import io.github.dobbylee.cherryk.application.correction.CorrectionOutputGuard
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderInput
import io.github.dobbylee.cherryk.application.correction.CorrectionResult
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.categoryOf
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.core.io.ClassPathResource
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.support.HttpRequestWrapper
import org.springframework.web.client.RestClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.net.URI

/**
 * Compares the correction prompt before detail tags with the current one on labelled synthetic
 * sentences. Real calls are billed, so without --execute it only prints the plan.
 *
 * `./backend/gradlew -p backend compareCorrectionPrompts --args="--execute"` reads
 * OPENAI_API_KEY, AI_TEXT_MODEL, and AI_REASONING_EFFORT. `--max-calls=N` lowers the call cap.
 * `--fake-server=http://127.0.0.1:PORT` sends every call there with a dummy key instead.
 */
object CorrectionPromptComparison {
    @JvmStatic
    fun main(args: Array<String>) {
        compareCorrectionPrompts(args.toList(), System.getenv())
    }
}

internal data class ComparisonSentence(
    val text: String,
    /** Every acceptable correction. Equal to [text] when nothing is wrong. */
    val corrected: List<String>,
    val detailTag: String?,
    val errorPattern: String?,
)

internal fun comparisonSentences(): List<ComparisonSentence> =
    ClassPathResource("correction-comparison.json").inputStream.use {
        jacksonObjectMapper().readValue(it)
    }

internal fun compareCorrectionPrompts(
    args: List<String>,
    environment: Map<String, String>,
    print: (String) -> Unit = ::println,
) {
    // Only the bare flag spends money. --execute=false must not count as consent.
    val execute = "--execute" in args
    val options =
        (args - "--execute").associate { argument ->
            val name = argument.substringBefore('=')
            require('=' in argument && name in setOf("--max-calls", "--fake-server")) {
                "Unsupported argument $argument. Use --execute, --max-calls=N, or --fake-server=http://127.0.0.1:PORT."
            }
            name to argument.substringAfter('=')
        }
    val maxCalls = options["--max-calls"]?.toInt() ?: MAX_CALLS
    require(maxCalls in 2..MAX_CALLS) { "--max-calls must be between 2 and $MAX_CALLS." }
    val fakeServer = options["--fake-server"]?.let(URI::create)
    require(fakeServer == null || (fakeServer.scheme == "http" && fakeServer.host == "127.0.0.1")) {
        "--fake-server must be on http://127.0.0.1."
    }

    val model = environment["AI_TEXT_MODEL"].orEmpty()
    val reasoningEffort = environment["AI_REASONING_EFFORT"].orEmpty()
    print("Model ${model.ifBlank { "not set" }}, reasoning effort ${reasoningEffort.ifBlank { "not set" }}.")
    if (reasoningEffort.isBlank()) {
        print("WARNING: without AI_REASONING_EFFORT the model default applies, which can differ from Production.")
    }
    val sentences = comparisonSentences().take(maxCalls / 2)
    print("${sentences.size} synthetic sentences x 2 prompts = ${sentences.size * 2} calls, one attempt each.")
    if (!execute) {
        print("Nothing was sent. Add --execute to make these calls.")
        return
    }

    val properties =
        OpenAiCorrectionProperties(
            apiKey = if (fakeServer == null) environment["OPENAI_API_KEY"].orEmpty() else "fake-key",
            model = model,
            reasoningEffort = reasoningEffort,
        )
    require(properties.apiKey.isNotBlank() && properties.model.isNotBlank()) {
        "OPENAI_API_KEY and AI_TEXT_MODEL are required."
    }
    val before = PromptRun("before", fakeServer, properties, ::previousPrompt)
    val after = PromptRun("after", fakeServer, properties, ::currentPrompt)
    val stopped = !runAll(sentences, before, after, print)
    printResult(before, after, stopped, print)
}

/** Returns false when repeated failures stopped the run. */
private fun runAll(
    sentences: List<ComparisonSentence>,
    before: PromptRun,
    after: PromptRun,
    print: (String) -> Unit,
): Boolean {
    var failuresInARow = 0
    for ((index, sentence) in sentences.withIndex()) {
        // Alternate the order so that neither prompt always benefits from a warm connection.
        for (run in if (index % 2 == 0) listOf(before, after) else listOf(after, before)) {
            val answer = run.answer(sentence)
            if (!answer.correctedAsExpected || !answer.detailMatches) {
                print("${sentence.text} [${sentence.detailTag ?: "no error"}] ${answer.describe()}")
            }
            failuresInARow = if (answer.failure == null) 0 else failuresInARow + 1
            if (failuresInARow == MAX_FAILURES_IN_A_ROW) {
                print("Stopped after $MAX_FAILURES_IN_A_ROW failures in a row.")
                return false
            }
        }
    }
    return true
}

private fun printResult(
    before: PromptRun,
    after: PromptRun,
    stopped: Boolean,
    print: (String) -> Unit,
) {
    // A failed call says nothing about quality, and dropping it from one side only would favor
    // the other prompt.
    val answered = before.answeredTexts() intersect after.answeredTexts()
    val beforeAnswers = before.answers.filter { it.sentence.text in answered }
    val afterAnswers = after.answers.filter { it.sentence.text in answered }
    print("Quality uses the ${answered.size} sentences that both prompts answered.")
    print(before.summary(beforeAnswers))
    print(after.summary(afterAnswers))

    val scoredBefore = beforeAnswers.filter { it.sentence.scored }
    val scoredAfter = afterAnswers.filter { it.sentence.scored }
    val noTimeouts = "no call timed out after the change" to (after.count(FailureKind.TIMEOUT) == 0)
    if (stopped || scoredAfter.size < MIN_SCORED_SENTENCES) {
        if (!noTimeouts.second) {
            print("FAIL ${noTimeouts.first}")
        }
        print(
            "INCONCLUSIVE: ${scoredAfter.size} scored sentences were compared" +
                (if (stopped) " before the run stopped" else "") + "; at least $MIN_SCORED_SENTENCES are needed.",
        )
        return
    }
    listOf(
        noTimeouts,
        "invalid outputs are not more than before" to
            (after.count(FailureKind.INVALID_OUTPUT) <= before.count(FailureKind.INVALID_OUTPUT)),
        "expected corrections are not fewer than before" to
            (scoredAfter.count { it.correctedAsExpected } >= scoredBefore.count { it.correctedAsExpected }),
        "changes to correct sentences are not more than before" to
            (scoredAfter.count { it.changedCorrectSentence } <= scoredBefore.count { it.changedCorrectSentence }),
        "category accuracy is at least 90%" to (scoredAfter.share { it.categoryMatches } >= 0.9),
        "detail tag accuracy is at least 80%" to (scoredAfter.share { it.detailMatches } >= 0.8),
    ).forEach { (criterion, met) -> print("${if (met) "PASS" else "FAIL"} $criterion") }
    print("An unexpected correction can still be acceptable. Read the listed ones before deciding.")
}

private enum class FailureKind { TIMEOUT, INVALID_OUTPUT, REQUEST_FAILED }

private class PromptRun(
    private val name: String,
    fakeServer: URI?,
    properties: OpenAiCorrectionProperties,
    prompt: (RestClient, OpenAiCorrectionProperties) -> (String) -> Answer,
) {
    private val usage = TokenUsage()
    private val correct =
        prompt(
            OpenAiCorrectionConfiguration().openAiCorrectionRestClient(comparisonBuilder(fakeServer, usage), properties),
            properties,
        )
    val answers = mutableListOf<ScoredAnswer>()

    fun answer(sentence: ComparisonSentence): ScoredAnswer {
        val startedAt = System.nanoTime()
        val result = runCatching { correct(sentence.text) }
        val seconds = (System.nanoTime() - startedAt) / 1e9
        return ScoredAnswer(name, sentence, result.getOrNull(), result.exceptionOrNull(), seconds).also(answers::add)
    }

    fun answeredTexts(): Set<String> = answers.filter { it.failure == null }.map { it.sentence.text }.toSet()

    fun count(kind: FailureKind): Int = answers.count { it.failure?.kind() == kind }

    fun summary(compared: List<ScoredAnswer>): String {
        val scored = compared.filter { it.sentence.scored }
        val unscored = compared.filterNot { it.sentence.scored }
        val seconds = answers.map(ScoredAnswer::seconds).sorted()

        fun percent(matches: (ScoredAnswer) -> Boolean) = "%.0f%%".format(scored.share(matches) * 100)

        return listOfNotNull(
            "$name: expected correction ${scored.count { it.correctedAsExpected }}/${scored.size}",
            "changed correct sentences ${scored.count { it.changedCorrectSentence }}",
            "category ${percent { it.categoryMatches }}",
            // The earlier prompt has neither, so only the category is comparable.
            "detail ${percent { it.detailMatches }}, pattern ${percent { it.patternMatches }}".takeIf { name == "after" },
            "naturalness (not scored) category ${unscored.count { it.categoryMatches }}/${unscored.size}",
            "timeouts ${count(FailureKind.TIMEOUT)}",
            "invalid outputs ${count(FailureKind.INVALID_OUTPUT)}",
            "other failures ${count(FailureKind.REQUEST_FAILED)} of ${answers.size} calls",
            "seconds p50 %.1f p95 %.1f max %.1f".format(
                seconds[seconds.size / 2],
                seconds[seconds.size * 95 / 100],
                seconds.last(),
            ),
            usage.toString(),
        ).joinToString(", ")
    }
}

/** The usage of every response, including the billed ones that failed a later check. */
private class TokenUsage {
    private var input = 0L
    private var cached = 0L
    private var output = 0L
    private var reasoning = 0L

    fun add(response: ByteArray) {
        val usage = runCatching { jacksonObjectMapper().readTree(response).path("usage") }.getOrNull() ?: return
        input += usage.path("input_tokens").asLong(0)
        cached += usage.path("input_tokens_details").path("cached_tokens").asLong(0)
        output += usage.path("output_tokens").asLong(0)
        reasoning += usage.path("output_tokens_details").path("reasoning_tokens").asLong(0)
    }

    override fun toString() = "tokens input $input (cached $cached) output $output (reasoning $reasoning)"
}

private data class Answer(
    val correctedText: String,
    val categories: List<LearningCategory>,
    val detailTags: List<DetailTag> = emptyList(),
    val errorPatterns: List<ErrorPattern?> = emptyList(),
)

private data class ScoredAnswer(
    val prompt: String,
    val sentence: ComparisonSentence,
    val answer: Answer?,
    val failure: Throwable?,
    val seconds: Double,
) {
    val correctedAsExpected = answer != null && answer.correctedText.trim() in sentence.corrected
    val changedCorrectSentence = sentence.detailTag == null && answer != null && !correctedAsExpected
    private val expectedTag = sentence.detailTag?.let(DetailTag::fromDatabase)

    // One sentence has one error, so every reported mistake must carry its label.
    val categoryMatches = answer?.categories?.distinct() == listOfNotNull(expectedTag?.category)
    val detailMatches =
        if (prompt == "before") categoryMatches else answer?.detailTags?.distinct() == listOfNotNull(expectedTag)
    val patternMatches =
        detailMatches &&
            answer?.errorPatterns?.distinct() == listOf(sentence.errorPattern?.let(ErrorPattern::fromDatabase))

    fun describe(): String =
        failure?.let { "$prompt failed: ${it.kind()} ${it.safeDetail()}" }
            ?: "$prompt: ${answer?.correctedText} ${answer?.detailTags?.ifEmpty { answer.categories }}"
}

/** An unnatural but grammatical sentence has no single right correction or category. */
private val ComparisonSentence.scored: Boolean
    get() = detailTag != DetailTag.NATURALNESS.databaseValue

/** The share of sentences with an error for which [matches] holds. */
private fun List<ScoredAnswer>.share(matches: (ScoredAnswer) -> Boolean): Double =
    filter { it.sentence.detailTag != null }.let { if (it.isEmpty()) 0.0 else it.count(matches).toDouble() / it.size }

private fun Throwable.kind(): FailureKind =
    when (this) {
        is CorrectionProviderException ->
            when (code) {
                "timeout" -> FailureKind.TIMEOUT
                "request_failed" -> FailureKind.REQUEST_FAILED
                else -> FailureKind.INVALID_OUTPUT
            }
        is OpenAiResponseFailure ->
            when (kind) {
                OpenAiResponseFailureKind.TIMEOUT -> FailureKind.TIMEOUT
                OpenAiResponseFailureKind.HTTP_STATUS,
                OpenAiResponseFailureKind.REQUEST_FAILED,
                -> FailureKind.REQUEST_FAILED
                else -> FailureKind.INVALID_OUTPUT
            }
        else -> FailureKind.INVALID_OUTPUT
    }

/** Provider exceptions carry fixed messages with at most a status code. */
private fun Throwable.safeDetail(): String =
    when (this) {
        is CorrectionProviderException -> message.orEmpty()
        is OpenAiResponseFailure -> metricOutcome
        else -> javaClass.simpleName
    }

private fun currentPrompt(
    restClient: RestClient,
    properties: OpenAiCorrectionProperties,
): (String) -> Answer {
    val provider = OpenAiCorrectionProvider(restClient, properties, jacksonObjectMapper(), SimpleMeterRegistry())
    return { text ->
        val result = CorrectionOutputGuard().guard(text, provider.correct(CorrectionProviderInput(text, LEVEL)))
        Answer(
            correctedText = result.correctedText,
            categories = result.mistakes.map { it.category },
            detailTags = result.mistakes.map { it.detailTag },
            errorPatterns = result.mistakes.map { it.errorPattern },
        )
    }
}

/** The request as it was before detail tags. Do not update it with the current prompt. */
private fun previousPrompt(
    restClient: RestClient,
    properties: OpenAiCorrectionProperties,
): (String) -> Answer {
    val objectMapper = jacksonObjectMapper()
    val transport = OpenAiResponsesTransport(restClient, properties.model, "correction", SimpleMeterRegistry())
    return { text ->
        val input = mapOf("text" to text, "level" to LEVEL.databaseValue, "correctionStyle" to "minimal")
        val request =
            mutableMapOf<String, Any>(
                "model" to properties.model,
                "instructions" to PREVIOUS_INSTRUCTIONS,
                "input" to objectMapper.writeValueAsString(input),
                "store" to false,
                "text" to mapOf("format" to objectMapper.readTree(PREVIOUS_FORMAT)),
            )
        if (properties.reasoningEffort.isNotBlank()) {
            request["reasoning"] = OpenAiReasoning(properties.reasoningEffort)
        }
        val output = objectMapper.readTree(transport.execute(properties.apiKey, request))
        val guarded =
            CorrectionOutputGuard().guard(
                text,
                CorrectionResult(
                    correctedText = output.get("correctedText").stringValue(),
                    explanationEn = output.get("explanationEn").stringValue(),
                    mistakes = emptyList(),
                ),
            )
        Answer(
            correctedText = guarded.correctedText,
            categories =
                output.get("mistakes").values().map {
                    categoryOf(detailTag = null, tag = GrammarTag.fromDatabase(it.get("tag").stringValue()))
                },
        )
    }
}

private fun comparisonBuilder(
    fakeServer: URI?,
    usage: TokenUsage,
): RestClient.Builder =
    RestClient.builder().requestInterceptor { request, body, execution ->
        val sent =
            if (fakeServer == null) {
                request
            } else {
                object : HttpRequestWrapper(request) {
                    override fun getURI(): URI = fakeServer.resolve(request.uri.path)
                }
            }
        val response = execution.execute(sent, body)
        val content = response.body.readAllBytes()
        usage.add(content)
        object : ClientHttpResponse by response {
            override fun getBody() = content.inputStream()
        }
    }

private const val MAX_CALLS = 120
private const val MAX_FAILURES_IN_A_ROW = 5

/** Of the 57 scored sentences. */
private const val MIN_SCORED_SENTENCES = 50
private val LEVEL = UserLevel.BEGINNER

private val PREVIOUS_INSTRUCTIONS =
    listOf(
        "You correct Korean learner writing.",
        "Preserve meaning and make the smallest correction that fixes real errors.",
        "Do not over-correct natural casual Korean.",
        "Preserve line breaks and paragraph breaks. Do not treat layout-only line-break changes as mistakes.",
        "correctedText must be Korean and must never be an English translation.",
        "Each mistake must describe a real change: originalPart and correctedPart must differ and must match the relevant source and corrected text exactly.",
        "Return English explanations and tags only from the allowed enum.",
    ).joinToString("\n")

private val PREVIOUS_FORMAT =
    """
    {
      "type": "json_schema",
      "name": "korean_correction",
      "strict": true,
      "schema": {
        "type": "object",
        "additionalProperties": false,
        "required": ["correctedText", "explanationEn", "mistakes"],
        "properties": {
          "correctedText": {"type": "string"},
          "explanationEn": {"type": "string"},
          "mistakes": {
            "type": "array",
            "items": {
              "type": "object",
              "additionalProperties": false,
              "required": ["tag", "originalPart", "correctedPart", "explanationEn", "severity"],
              "properties": {
                "tag": {
                  "type": "string",
                  "enum": [
                    "particle_subject", "particle_topic", "particle_object", "particle_location",
                    "verb_conjugation", "honorific", "spacing", "word_choice", "sentence_order",
                    "missing_word", "unnatural"
                  ]
                },
                "originalPart": {"type": "string"},
                "correctedPart": {"type": "string"},
                "explanationEn": {"type": "string"},
                "severity": {"type": "string", "enum": ["minor", "major"]}
              }
            }
          }
        }
      }
    }
    """.trimIndent()
