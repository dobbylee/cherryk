package io.github.dobbylee.cherryk.infrastructure.provider.openai

import io.github.dobbylee.cherryk.application.correction.CorrectionApplicationService
import io.github.dobbylee.cherryk.application.correction.CorrectionOutputGuard
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistence
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistenceInput
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderInput
import io.github.dobbylee.cherryk.application.correction.CorrectionRequest
import io.github.dobbylee.cherryk.application.correction.PersistedCorrection
import io.github.dobbylee.cherryk.application.usage.FakeUsageRateLimiter
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageQuota
import io.github.dobbylee.cherryk.application.usage.UsageReservation
import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.mock.http.client.MockClientHttpRequest
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.SocketTimeoutException
import java.time.Clock
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpenAiCorrectionProviderTest {
    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = jacksonObjectMapper()
    private val retryWaits = mutableListOf<Duration>()
    private lateinit var server: MockRestServiceServer
    private lateinit var provider: OpenAiCorrectionProvider

    @BeforeEach
    fun setUp() {
        val builder = RestClient.builder()
        server = MockRestServiceServer.bindTo(builder).build()
        provider =
            OpenAiCorrectionProvider(
                restClient = builder.build(),
                properties = properties(reasoningEffort = "low"),
                objectMapper = objectMapper,
                meterRegistry = meterRegistry,
                retryWaiter = retryWaits::add,
            )
    }

    @Test
    fun `sends the stateless strict structured-output contract and parses correction`() {
        server
            .expect(requestTo(RESPONSES_URL))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer test-key"))
            .andExpect(content().string(containsString(""""model":"test-model"""")))
            .andExpect(content().string(containsString(""""reasoning":{"effort":"low"}""")))
            .andExpect(content().string(containsString(""""store":false""")))
            .andExpect(content().string(containsString(""""correctionStyle\":\"minimal\"""")))
            .andExpect(content().string(containsString(""""level\":\"beginner\"""")))
            .andExpect { request ->
                val requestJson =
                    objectMapper.readTree((request as MockClientHttpRequest).bodyAsString)
                assertEquals(
                    objectMapper.readTree(EXPECTED_CORRECTION_FORMAT),
                    requestJson["text"]["format"],
                )
                val instructions = requestJson["instructions"].stringValue()
                DetailTag.entries.forEach { tag ->
                    assertTrue("\n- ${tag.databaseValue}: " in instructions, tag.databaseValue)
                }
            }
            .andRespond(
                withSuccess(
                    response(
                        """
                        {
                          "correctedText": "저는 학교에 가요.",
                          "explanationEn": "Use the destination particle.",
                          "mistakes": [{
                            "detailTag": "particle_location",
                            "errorPattern": "substitution",
                            "originalPart": "학교를",
                            "correctedPart": "학교에",
                            "explanationEn": "Use 에 for a destination.",
                            "severity": "minor"
                          }]
                        }
                        """.trimIndent(),
                    ),
                    MediaType.APPLICATION_JSON,
                ),
            )

        val result = provider.correct(input())

        assertEquals("저는 학교에 가요.", result.correctedText)
        assertEquals(DetailTag.PARTICLE_LOCATION, result.mistakes.single().detailTag)
        assertEquals(ErrorPattern.SUBSTITUTION, result.mistakes.single().errorPattern)
        assertEquals(GrammarTag.PARTICLE_LOCATION, result.mistakes.single().tag)
        assertEquals(MistakeSeverity.MINOR, result.mistakes.single().severity)
        assertEquals(emptyList(), retryWaits)
        server.verify()
    }

    @Test
    fun `retries a transient response once with the same request`() {
        repeat(2) { attempt ->
            server
                .expect(requestTo(RESPONSES_URL))
                .andExpect(content().string(containsString("저는 학교를 가요.")))
                .andRespond(
                    if (attempt == 0) {
                        withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                    } else {
                        withSuccess(response(validOutput()), MediaType.APPLICATION_JSON)
                    },
                )
        }

        val result = provider.correct(input())

        assertEquals("저는 학교에 가요.", result.correctedText)
        assertEquals(listOf(Duration.ofMillis(200)), retryWaits)
        server.verify()
    }

    @Test
    fun `does not retry a non-transient or nonstandard response`() {
        val responses =
            listOf(
                withStatus(HttpStatus.BAD_REQUEST) to "request_failed",
                withRawStatus(600) to "invalid_response",
            )
        responses.forEach { (response, _) ->
            server
                .expect(requestTo(RESPONSES_URL))
                .andRespond(response)
        }

        responses.forEach { (_, expectedCode) ->
            val exception =
                assertFailsWith<CorrectionProviderException> {
                    provider.correct(input())
                }
            assertEquals(expectedCode, exception.code)
        }

        assertEquals(emptyList(), retryWaits)
        server.verify()
    }

    @Test
    fun `does not retry a timed out correction request`() {
        server
            .expect(requestTo(RESPONSES_URL))
            .andRespond {
                throw ResourceAccessException(
                    "Do not expose this transport message.",
                    SocketTimeoutException(),
                )
            }

        val exception =
            assertFailsWith<CorrectionProviderException> {
                provider.correct(input())
            }

        assertEquals("timeout", exception.code)
        assertEquals("OpenAI correction request timed out.", exception.message)
        assertEquals(emptyList(), retryWaits)
        server.verify()
    }

    @Test
    fun `rejects refusals incomplete responses invalid JSON and invalid enums without retry`() {
        val responses =
            listOf(
                """
                {
                  "status": "completed",
                  "output": [{
                    "content": [{"type": "refusal", "refusal": "No."}]
                  }]
                }
                """.trimIndent(),
                """{"status":"incomplete","output":[]}""",
                "not JSON",
                response("not JSON"),
                response(classifiedOutput(detailTag = "invented_tag")),
                // A v1 tag that is not a detail tag.
                response(classifiedOutput(detailTag = "missing_word")),
                response(classifiedOutput(errorPattern = "invented_pattern")),
            )

        responses.forEach { responseBody ->
            server
                .expect(requestTo(RESPONSES_URL))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON))
        }

        responses.indices.forEach {
            val exception =
                assertFailsWith<CorrectionProviderException> {
                    provider.correct(input())
                }
            assertEquals("invalid_response", exception.code)
        }
        assertEquals(emptyList(), retryWaits)
        server.verify()
    }

    @Test
    fun `a classification outside the schema releases the usage reservation`() {
        val outputs =
            listOf(
                classifiedOutput(detailTag = "invented_tag"),
                classifiedOutput(errorPattern = "invented_pattern"),
            )
        outputs.forEach { output ->
            server
                .expect(requestTo(RESPONSES_URL))
                .andRespond(withSuccess(response(output), MediaType.APPLICATION_JSON))
        }

        outputs.forEach { _ ->
            val events = mutableListOf<String>()
            val service =
                CorrectionApplicationService(
                    rateLimiter = FakeUsageRateLimiter(),
                    usageQuota =
                        object : UsageQuota {
                            override fun reserve(
                                userId: Long,
                                feature: UsageFeature,
                                units: Long,
                            ) = UsageReservation(1, feature, units).also { events += "reserve" }

                            override fun commit(reservation: UsageReservation) {
                                events += "commit"
                            }

                            override fun release(reservation: UsageReservation) {
                                events += "release"
                            }
                        },
                    provider = provider,
                    outputGuard = CorrectionOutputGuard(),
                    persistence =
                        object : CorrectionPersistence {
                            override fun persist(input: CorrectionPersistenceInput): PersistedCorrection =
                                error("An invalid correction must not be stored.")
                        },
                    clock = Clock.systemUTC(),
                )

            val exception =
                assertFailsWith<CorrectionProviderException> {
                    service.correct(1, CorrectionRequest("저는 학교를 가요.", CorrectionInputType.TEXT, UserLevel.BEGINNER))
                }

            assertEquals("invalid_response", exception.code)
            assertEquals(listOf("reserve", "release"), events)
        }
        server.verify()
    }

    @Test
    fun `fails before HTTP when required configuration is missing`() {
        val unconfigured =
            OpenAiCorrectionProvider(
                restClient = RestClient.create(),
                properties = properties(apiKey = ""),
                objectMapper = objectMapper,
                meterRegistry = meterRegistry,
            )

        val exception =
            assertFailsWith<CorrectionProviderException> {
                unconfigured.correct(input())
            }

        assertEquals("not_configured", exception.code)
        assertEquals("OpenAI correction is not configured.", exception.message)
    }

    private fun input() =
        CorrectionProviderInput(
            text = "저는 학교를 가요.",
            level = UserLevel.BEGINNER,
        )

    private fun properties(
        apiKey: String = "test-key",
        reasoningEffort: String = "",
    ) = OpenAiCorrectionProperties(
        apiKey = apiKey,
        model = "test-model",
        reasoningEffort = reasoningEffort,
        timeout = Duration.ofSeconds(10),
        maxAttempts = 2,
        retryDelay = Duration.ofMillis(200),
    )

    @Test
    fun `times every attempt and counts billed tokens even when the response is refused`() {
        server.expect(requestTo(RESPONSES_URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))
        server
            .expect(requestTo(RESPONSES_URL))
            .andRespond(
                withSuccess(
                    """
                    {
                      "status": "completed",
                      "output": [{"content": [{"type": "refusal", "refusal": "No."}]}],
                      "usage": {
                        "input_tokens": 100,
                        "input_tokens_details": {"cached_tokens": 40},
                        "output_tokens": 7
                      }
                    }
                    """.trimIndent(),
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertFailsWith<CorrectionProviderException> { provider.correct(input()) }

        assertEquals(1, attempts("http_503"))
        assertEquals(1, attempts("refusal"))
        assertEquals(60.0, tokens("input"))
        assertEquals(40.0, tokens("cached_input"))
        assertEquals(7.0, tokens("output"))
    }

    @Test
    fun `an unexpected usage shape does not fail a completed correction`() {
        listOf(
            "null",
            "[]",
            "\"n/a\"",
            """{"input_tokens":"many","input_tokens_details":null}""",
            """{"input_tokens":1,"input_tokens_details":{"cached_tokens":5},"output_tokens":-1}""",
        ).forEach { usage ->
            server.reset()
            server
                .expect(requestTo(RESPONSES_URL))
                .andRespond(
                    withSuccess(
                        response(validOutput()).replaceFirst("{", """{"usage": $usage,"""),
                        MediaType.APPLICATION_JSON,
                    ),
                )

            assertEquals("저는 학교에 가요.", provider.correct(input()).correctedText)
        }
        assertEquals(5, attempts("success"))
    }

    private fun attempts(outcome: String): Long =
        meterRegistry
            .get("cherryk.provider.calls")
            .tags("provider", "openai", "operation", "correction", "outcome", outcome)
            .timer()
            .count()

    private fun tokens(type: String): Double =
        meterRegistry
            .get("cherryk.provider.tokens")
            .tags("operation", "correction", "model", "test-model", "type", type)
            .counter()
            .count()

    private fun response(output: String): String =
        """
        {
          "status": "completed",
          "output": [{
            "type": "message",
            "content": [{
              "type": "output_text",
              "text": ${objectMapper.writeValueAsString(output)}
            }]
          }]
        }
        """.trimIndent()

    private fun classifiedOutput(
        detailTag: String = "particle_location",
        errorPattern: String = "substitution",
    ) = """
        {
          "correctedText": "저는 학교에 가요.",
          "explanationEn": "Use the destination particle.",
          "mistakes": [{
            "detailTag": "$detailTag",
            "errorPattern": "$errorPattern",
            "originalPart": "학교를",
            "correctedPart": "학교에",
            "explanationEn": "Use 에 for a destination.",
            "severity": "minor"
          }]
        }
        """.trimIndent()

    private fun validOutput() =
        """
        {
          "correctedText": "저는 학교에 가요.",
          "explanationEn": "Use the destination particle.",
          "mistakes": []
        }
        """.trimIndent()

    private companion object {
        const val RESPONSES_URL = "https://api.openai.com/v1/responses"
        val EXPECTED_CORRECTION_FORMAT =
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
                      "required": [
                        "detailTag",
                        "errorPattern",
                        "originalPart",
                        "correctedPart",
                        "explanationEn",
                        "severity"
                      ],
                      "properties": {
                        "detailTag": {
                          "type": "string",
                          "enum": [
                            "particle_subject",
                            "particle_topic",
                            "particle_object",
                            "particle_location",
                            "particle_other",
                            "ending_tense",
                            "ending_connective",
                            "ending_final",
                            "ending_adnominal",
                            "conjugation_form",
                            "word_meaning",
                            "word_collocation",
                            "spelling",
                            "spacing",
                            "word_order",
                            "honorific_subject",
                            "speech_level",
                            "naturalness"
                          ]
                        },
                        "errorPattern": {
                          "type": "string",
                          "enum": ["omission", "addition", "substitution", "misformation"]
                        },
                        "originalPart": {"type": "string"},
                        "correctedPart": {"type": "string"},
                        "explanationEn": {"type": "string"},
                        "severity": {
                          "type": "string",
                          "enum": ["minor", "major"]
                        }
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent()
    }
}
