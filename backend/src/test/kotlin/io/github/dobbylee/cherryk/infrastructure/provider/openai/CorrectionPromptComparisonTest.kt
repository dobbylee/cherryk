package io.github.dobbylee.cherryk.infrastructure.provider.openai

import com.sun.net.httpserver.HttpServer
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Uses a local fake server only. */
class CorrectionPromptComparisonTest {
    private val objectMapper = jacksonObjectMapper()
    private val requests = CopyOnWriteArrayList<JsonNode>()
    private val authorizations = CopyOnWriteArrayList<String>()
    private val printed = mutableListOf<String>()

    /** Receives the number of the call, from 1. */
    @Volatile
    private var failWhen: (Int) -> Boolean = { false }
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/responses") { exchange ->
                val request = objectMapper.readTree(exchange.requestBody.readBytes())
                requests.add(request)
                authorizations.add(exchange.requestHeaders.getFirst("Authorization"))
                val failed = failWhen(requests.size)
                val body = if (failed) "{}".toByteArray() else objectMapper.writeValueAsBytes(fakeResponse(request))
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(if (failed) 503 else 200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    private val fakeServer = "--fake-server=http://127.0.0.1:${server.address.port}"
    private val environment = mapOf("OPENAI_API_KEY" to "secret-test-key", "AI_TEXT_MODEL" to "fake-model")

    @AfterEach
    fun stopServer() = server.stop(0)

    @Test
    fun `labels every detail tag three times and keeps correct sentences unlabelled`() {
        val sentences = comparisonSentences()

        assertEquals(60, sentences.map { it.text }.distinct().size)
        assertEquals(
            DetailTag.entries.associate { it.databaseValue to 3 } + mapOf(null to 6),
            sentences.groupingBy { it.detailTag }.eachCount(),
        )
        sentences.forEach { assertEquals(it.detailTag == null, it.text in it.corrected, it.text) }
    }

    @Test
    fun `sends nothing without the exact execute flag`() {
        run()
        listOf("--execute=false", "--execute=true", "--execute=", "--exec", "execute", "--max-calls", "--max-calls=121")
            .forEach { argument ->
                assertFailsWith<IllegalArgumentException>(argument) { run(argument) }
                assertFailsWith<IllegalArgumentException>(argument) {
                    // An unknown argument also stops a run that has the flag.
                    run("--execute", argument)
                }
            }

        assertEquals(0, requests.size)
        assertTrue("120 calls" in output())
        assertTrue("Model fake-model, reasoning effort not set." in output())
        assertTrue("WARNING: without AI_REASONING_EFFORT" in output())
    }

    @Test
    fun `scores both prompts and totals their tokens without exposing the key`() {
        run("--execute")

        assertEquals(120, requests.size)
        assertTrue(requests.all { !it.get("store").booleanValue() })
        assertEquals(setOf("Bearer fake-key"), authorizations.toSet())
        assertTrue("before: expected correction 57/57, changed correct sentences 0, category 100%," in output(), output())
        assertTrue("category 100%, detail 100%, pattern 100%, naturalness (not scored) category 3/3" in output(), output())
        assertEquals(2, printed.count { "tokens input 6000 (cached 1200) output 600 (reasoning 300)" in it }, output())
        assertEquals(6, printed.count { it.startsWith("PASS") }, output())
        assertEquals(0, printed.count { it.startsWith("FAIL") }, output())
        assertTrue("secret-test-key" !in output() && "fake-key" !in output())
    }

    @Test
    fun `a request failure of either prompt drops the sentence from both`() {
        // Calls alternate before-after, after-before: these are one failure of each prompt.
        failWhen = { it == 1 || it == 6 }

        run("--execute")

        assertEquals(2, printed.count { "expected correction 55/55" in it }, output())
        assertEquals(1, printed.count { it.startsWith("before:") && "other failures 1 of 60" in it }, output())
        assertEquals(1, printed.count { it.startsWith("after:") && "other failures 1 of 60" in it }, output())
        assertEquals(6, printed.count { it.startsWith("PASS") }, output())
    }

    @Test
    fun `too few compared sentences are inconclusive`() {
        run("--execute", "--max-calls=40")

        assertEquals(40, requests.size)
        assertTrue("INCONCLUSIVE: 19 scored sentences" in output(), output())
        assertEquals(0, printed.count { it.startsWith("PASS") }, output())
    }

    @Test
    fun `repeated failures stop the run with a summary`() {
        failWhen = { it > 4 }

        run("--execute")

        assertEquals(9, requests.size)
        assertTrue("Stopped after 5 failures in a row." in output(), output())
        assertEquals(2, printed.count { "tokens input 200 " in it }, output())
        assertTrue("INCONCLUSIVE: 2 scored sentences were compared before the run stopped" in output(), output())
        assertEquals(0, printed.count { it.startsWith("PASS") }, output())
    }

    private fun run(vararg arguments: String) =
        compareCorrectionPrompts(listOf(fakeServer, *arguments), environment, printed::add)

    private fun output(): String = printed.joinToString("\n")

    /** Answers with the expected label, in the schema that the request asks for. */
    private fun fakeResponse(request: JsonNode): Map<String, Any> {
        val text = objectMapper.readTree(request.get("input").stringValue()).get("text").stringValue()
        val sentence = comparisonSentences().single { it.text == text }
        val detailTag = sentence.detailTag?.let(DetailTag::fromDatabase)
        val asksForDetail = "detailTag" in request.get("text").toString()
        val mistakes =
            listOfNotNull(
                detailTag?.let {
                    val classification =
                        if (asksForDetail) {
                            mapOf(
                                "detailTag" to it.databaseValue,
                                "errorPattern" to (sentence.errorPattern ?: "misformation"),
                            )
                        } else {
                            // spelling maps to word_choice, whose category differs.
                            mapOf("tag" to if (it == DetailTag.SPELLING) "spacing" else it.baseLegacyTag.databaseValue)
                        }
                    classification +
                        mapOf(
                            "originalPart" to text,
                            "correctedPart" to sentence.corrected.first(),
                            "explanationEn" to "Explanation.",
                            "severity" to "minor",
                        )
                },
            )
        val output =
            mapOf(
                "correctedText" to sentence.corrected.first(),
                "explanationEn" to "Explanation.",
                "mistakes" to mistakes,
            )
        return mapOf(
            "status" to "completed",
            "output" to
                listOf(
                    mapOf(
                        "content" to
                            listOf(mapOf("type" to "output_text", "text" to objectMapper.writeValueAsString(output))),
                    ),
                ),
            "usage" to
                mapOf(
                    "input_tokens" to 100,
                    "input_tokens_details" to mapOf("cached_tokens" to 20),
                    "output_tokens" to 10,
                    "output_tokens_details" to mapOf("reasoning_tokens" to 5),
                ),
        )
    }
}
