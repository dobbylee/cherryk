package io.github.dobbylee.cherryk.infrastructure.errortracking

import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.support.MutableClock
import io.github.dobbylee.cherryk.support.SentryCollector
import io.sentry.Attachment
import io.sentry.Breadcrumb
import io.sentry.Hint
import io.sentry.Sentry
import io.sentry.protocol.User
import jakarta.servlet.http.Cookie
import org.apache.catalina.connector.ClientAbortException
import org.apache.tomcat.util.http.InvalidParameterException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.session.web.http.SessionRepositoryFilter
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.net.ServerSocket
import java.net.SocketException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SentryErrorTrackingTest {
    private val collector = SentryCollector()
    private val clock = MutableClock(Instant.parse("2026-12-25T00:00:00Z"))
    private var tracking = SentryErrorTracking(ErrorTrackingProperties(), clock)
    private val probe = FailureProbeController()

    @AfterEach
    fun close() {
        tracking.stop()
        collector.close()
    }

    @Test
    fun `sends only allowlisted fields of a handled failure`() {
        start(collector.dsn, environment = "production", release = "0123abc")
        probe.failure = HandledFailure(IllegalStateException(PRIVATE_VALUES.joinToString(), RuntimeException(LEARNER_TEXT)))

        mockMvc().perform(sensitiveRequest()).andExpect(status().isServiceUnavailable)

        val envelope = collector.drain().single()
        PRIVATE_VALUES.forEach { assertFalse(envelope.raw.contains(it), it) }
        assertEquals(setOf("event_id", "sdk", "sent_at"), envelope.header.propertyNames().toSet())
        val event = envelope.event
        assertEquals(ALLOWED_EVENT_PATHS, event.fieldPaths())
        assertEquals("error", event["level"].stringValue())
        assertEquals("production", event["environment"].stringValue())
        assertEquals("0123abc", event["release"].stringValue())
        assertEquals("/probe/{id}", event["transaction"].stringValue())
        assertEquals("POST", envelope.tag("http.method"))
        assertEquals("503", envelope.tag("http.status_code"))
        assertEquals(
            listOf("RuntimeException", "IllegalStateException", "HandledFailure"),
            envelope.exceptionTypes,
        )
        assertNull(event["fingerprint"], "unknown failures keep stack trace grouping")
    }

    @Test
    fun `sends an unhandled failure once and rethrows it unchanged`() {
        start(collector.dsn)
        val failure = IllegalArgumentException(LEARNER_TEXT)
        probe.failure = failure

        val thrown = assertThrows<Exception> { mockMvc().perform(sensitiveRequest()) }

        assertSame(failure, thrown.cause)
        val envelope = collector.drain().single()
        assertEquals("500", envelope.tag("http.status_code"))
        assertEquals("development", envelope.event["environment"].stringValue())
        assertNull(envelope.event["release"])
        assertEquals("IllegalArgumentException", envelope.exceptionTypes.first())
        assertFalse(envelope.raw.contains(LEARNER_TEXT))
    }

    @Test
    fun `groups a known failure by code and route instead of stack trace`() {
        start(collector.dsn)
        fun fromOneCaller() = CorrectionProviderException("timeout", LEARNER_TEXT)

        fun fromAnotherCaller() = CorrectionProviderException("timeout", "other")

        val events =
            listOf(fromOneCaller(), fromAnotherCaller()).map {
                probe.failure = HandledFailure(it)
                clock.advance(Duration.ofHours(1))
                mockMvc().perform(sensitiveRequest())
                collector.drain().single()
            }

        assertEquals("timeout", events.first().tag("error.code"))
        assertEquals(1, events.map { it.event["fingerprint"] }.distinct().size)
        assertEquals("/probe/{id}", events.first().event["fingerprint"][1].stringValue())
    }

    @Test
    fun `sends a repeated failure once an hour`() {
        start(collector.dsn)
        probe.failure = HandledFailure(CorrectionProviderException("timeout", "timeout"))

        repeat(3) { mockMvc().perform(sensitiveRequest()).andExpect(status().isServiceUnavailable) }
        clock.advance(Duration.ofMinutes(59))
        mockMvc().perform(sensitiveRequest())
        assertEquals(1, collector.drain().size)

        clock.advance(Duration.ofMinutes(1))
        repeat(3) { mockMvc().perform(sensitiveRequest()) }
        assertEquals(1, collector.drain().size)
    }

    @Test
    fun `sends at most five different failures an hour and a held back one later`() {
        start(collector.dsn)

        fun failWith(code: String) {
            probe.failure = HandledFailure(CorrectionProviderException(code, code))
            mockMvc().perform(sensitiveRequest())
        }

        // An event the allowlist drops must not use up the budget.
        Sentry.captureMessage(LEARNER_TEXT)
        (1..6).forEach { failWith("code_$it") }
        assertEquals((1..5).map { "code_$it" }, collector.drain().map { it.tag("error.code") })

        clock.advance(Duration.ofHours(1))
        failWith("code_6")
        assertEquals(listOf<String?>("code_6"), collector.drain().map { it.tag("error.code") })
    }

    @Test
    fun `keeps failures of one type apart when they were thrown in different places`() {
        start(collector.dsn)

        fun oneBug() = IllegalStateException()

        fun anotherBug() = IllegalStateException()

        listOf(oneBug(), anotherBug(), oneBug()).forEach {
            probe.failure = HandledFailure(it)
            mockMvc().perform(sensitiveRequest())
        }

        assertEquals(2, collector.drain().size)
    }

    @Test
    fun `sends one event when threads fail the same way at once`() {
        start(collector.dsn)
        val ready = CountDownLatch(CONCURRENT_FAILURES)
        val threads =
            List(CONCURRENT_FAILURES) {
                Thread {
                    ready.countDown()
                    ready.await()
                    throw IllegalStateException(LEARNER_TEXT)
                }.apply { start() }
            }
        threads.forEach(Thread::join)

        assertEquals(1, collector.drain().size)
    }

    @Test
    fun `concurrent calls never exceed the budget`() {
        val budgets = List(2_000) { SentryEventBudget(clock) }
        val barrier = CyclicBarrier(CONCURRENT_FAILURES)
        val executor = Executors.newFixedThreadPool(CONCURRENT_FAILURES)
        try {
            val acquired =
                executor
                    .invokeAll(
                        List(CONCURRENT_FAILURES) { index ->
                            Callable {
                                budgets.map { budget ->
                                    // All threads meet on each fresh budget; every signature is asked for twice.
                                    barrier.await()
                                    budget.tryAcquire(listOf("${index / 2}"))
                                }
                            }
                        },
                    ).map { it.get() }

            budgets.indices.forEach { round -> assertEquals(5, acquired.count { it[round] }) }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `filter runs outside the session filter`() {
        val registration = ErrorTrackingConfiguration().serverErrorReportingFilter(ErrorTrackingProperties(), tracking)

        assertTrue(registration.order < SessionRepositoryFilter.DEFAULT_ORDER)
    }

    @Test
    fun `sends nothing for client errors and disconnected clients`() {
        start(collector.dsn)
        val filter = ServerErrorReportingFilter(tracking)
        listOf(
            ClientAbortException(SocketException("Broken pipe")),
            RuntimeException(ClientAbortException()),
            InvalidParameterException("bad encoding"),
        ).forEach { failure ->
            assertThrows<Exception> {
                filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse()) { _, _ -> throw failure }
            }
        }
        probe.failure = BadRequestFailure()
        mockMvc().perform(sensitiveRequest()).andExpect(status().isBadRequest)

        assertEquals(emptyList(), collector.drain())

        // A provider that drops its connection is our failure, not the client's.
        probe.failure = HandledFailure(SocketException("Connection reset by peer"))
        mockMvc().perform(sensitiveRequest())
        assertEquals(1, collector.drain().size)
    }

    @Test
    fun `omits the route and an unknown method when a request fails before routing`() {
        start(collector.dsn)
        val request = MockHttpServletRequest(LEARNER_EMAIL, "/api/v1/quizzes/$REAL_ID")

        assertThrows<IllegalStateException> {
            ServerErrorReportingFilter(tracking).doFilter(request, MockHttpServletResponse()) { _, _ ->
                throw IllegalStateException("session store")
            }
        }

        val envelope = collector.drain().single()
        assertNull(envelope.event["transaction"])
        assertNull(envelope.tag("http.method"))
        PRIVATE_VALUES.forEach { assertFalse(envelope.raw.contains(it), it) }
    }

    @Test
    fun `applies the allowlist to anything sent outside the filter`() {
        // Sessions are only sent with a release.
        start(collector.dsn, release = "0123abc")
        Sentry.configureScope { scope ->
            scope.user = User().apply { email = LEARNER_EMAIL }
            scope.setTag("http.method", LEARNER_TEXT)
            scope.setExtra("text", LEARNER_TEXT)
            scope.setTransaction("/api/v1/quizzes/$REAL_ID")
            scope.fingerprint = listOf(LEARNER_TEXT)
            scope.addBreadcrumb(Breadcrumb(LEARNER_TEXT))
            scope.addAttachment(Attachment(LEARNER_TEXT.toByteArray(), "text.txt"))
        }

        Sentry.captureMessage(LEARNER_TEXT)
        Sentry.captureException(
            IllegalStateException(LEARNER_TEXT),
            Hint.withAttachment(Attachment(LEARNER_TEXT.toByteArray(), "text.txt")),
        )
        Sentry.startSession()
        Sentry.endSession()
        Sentry.logger().error(LEARNER_TEXT)
        Sentry.metrics().count(LEARNER_TEXT)
        Sentry.startTransaction(LEARNER_TEXT, "test").finish()

        val envelopes = collector.drain()
        assertEquals(listOf(listOf("event")), envelopes.map { it.itemTypes })
        val envelope = envelopes.single()
        assertTrue(ALLOWED_EVENT_PATHS.containsAll(envelope.event.fieldPaths()))
        PRIVATE_VALUES.forEach { assertFalse(envelope.raw.contains(it), it) }
    }

    @Test
    fun `sends uncaught thread failures without their message or thread name`() {
        start(collector.dsn)

        Thread({ throw IllegalStateException(LEARNER_TEXT) }, LEARNER_EMAIL).apply {
            start()
            join()
        }

        val envelope = collector.drain().single()
        assertEquals("fatal", envelope.event["level"].stringValue())
        assertEquals(listOf("IllegalStateException"), envelope.exceptionTypes)
        PRIVATE_VALUES.forEach { assertFalse(envelope.raw.contains(it), it) }
    }

    @Test
    fun `a missing, invalid, or unreachable destination does not change responses`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val destinations =
            mapOf(
                "" to false,
                " " to false,
                "not-a-dsn" to false,
                "https://sentry.invalid/1" to false,
                "https://key@sentry.invalid" to false,
                "https://key@sentry.invalid:port/1" to false,
                "http://key@127.0.0.1:$closedPort/1" to true,
                "http://key@127.0.0.1:99999/1" to true,
            )
        probe.failure = HandledFailure(IllegalStateException())

        destinations.forEach { (dsn, running) ->
            start(dsn)
            assertEquals(running, tracking.isRunning, dsn)
            repeat(2) {
                mockMvc()
                    .perform(sensitiveRequest())
                    .andExpect(status().isServiceUnavailable)
                    .andExpect(content().string("unavailable"))
            }
            Sentry.flush(5_000)
            tracking.stop()
        }
        assertEquals(emptyList(), collector.drain())
    }

    private fun start(
        dsn: String,
        environment: String = "",
        release: String = "",
    ) {
        tracking = SentryErrorTracking(ErrorTrackingProperties(dsn, environment, release), clock).apply { start() }
    }

    private fun mockMvc(): MockMvc =
        MockMvcBuilders
            .standaloneSetup(probe)
            .addFilters<org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder>(
                ServerErrorReportingFilter(tracking),
            ).build()

    private fun sensitiveRequest() =
        post("/probe/$REAL_ID?q=$QUERY_VALUE")
            .header("Authorization", "Bearer $TOKEN")
            .header("X-Forwarded-For", CLIENT_ADDRESS)
            .cookie(Cookie("CHERRYK_SESSION", COOKIE_VALUE))
            .content("""{"text":"$LEARNER_TEXT","email":"$LEARNER_EMAIL"}""")
}

private class HandledFailure(
    cause: Throwable,
) : RuntimeException(LEARNER_TEXT, cause)

private class BadRequestFailure : RuntimeException(LEARNER_TEXT)

@RestController
private class FailureProbeController {
    lateinit var failure: Exception

    @PostMapping("/probe/{id}")
    fun fail(
        @PathVariable id: String,
    ): String = throw failure

    @ExceptionHandler
    fun handled(exception: HandledFailure) = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("unavailable")

    @ExceptionHandler
    fun badRequest(exception: BadRequestFailure) = ResponseEntity.badRequest().body("invalid")
}

/** Dotted names of every field, with array elements collapsed. */
private fun JsonNode.fieldPaths(prefix: String = ""): Set<String> =
    when {
        isObject -> propertyNames().flatMap { get(it).fieldPaths("$prefix.$it") }.toSet()
        isArray -> values().flatMap { it.fieldPaths(prefix) }.toSet()
        else -> setOf(prefix.removePrefix("."))
    }

private val ALLOWED_EVENT_PATHS =
    setOf(
        "event_id",
        "timestamp",
        "level",
        "platform",
        "release",
        "environment",
        "transaction",
        "tags.http.method",
        "tags.http.status_code",
        "exception.values.type",
        "exception.values.module",
        "exception.values.stacktrace.frames.module",
        "exception.values.stacktrace.frames.function",
        "exception.values.stacktrace.frames.filename",
        "exception.values.stacktrace.frames.lineno",
        "exception.values.stacktrace.frames.in_app",
    )

private const val LEARNER_TEXT = "저는 학교에 공부했어요"
private const val LEARNER_EMAIL = "learner@example.com"
private const val COOKIE_VALUE = "private-cookie-value"
private const val TOKEN = "private-token-value"
private const val QUERY_VALUE = "private-query-value"
private const val CONCURRENT_FAILURES = 16
private const val CLIENT_ADDRESS = "203.0.113.77"
private const val REAL_ID = "987654321987"
private val PRIVATE_VALUES =
    listOf(LEARNER_TEXT, LEARNER_EMAIL, COOKIE_VALUE, TOKEN, QUERY_VALUE, CLIENT_ADDRESS, REAL_ID)
