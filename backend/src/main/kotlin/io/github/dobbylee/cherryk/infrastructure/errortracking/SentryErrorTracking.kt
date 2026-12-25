package io.github.dobbylee.cherryk.infrastructure.errortracking

import io.sentry.AsyncHttpTransportFactory
import io.sentry.Hint
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.SentryOpenTelemetryMode
import io.sentry.SentryOptions
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import java.time.Clock

@ConfigurationProperties("cherryk.error-tracking")
data class ErrorTrackingProperties(
    val dsn: String = "",
    val environment: String = "",
    val release: String = "",
)

@Configuration
@EnableConfigurationProperties(ErrorTrackingProperties::class)
class ErrorTrackingConfiguration {
    /**
     * Runs outside the session and security filters, so exceptions they let through
     * are reported. A filter that handles its own exception is not covered: Spring
     * Security's OAuth2AuthorizationRequestRedirectFilter answers a failed login start
     * with a 500 and only logs the cause.
     */
    @Bean
    fun serverErrorReportingFilter(
        properties: ErrorTrackingProperties,
        errorTracking: SentryErrorTracking,
    ) = FilterRegistrationBean(ServerErrorReportingFilter(errorTracking)).apply {
        order = Ordered.HIGHEST_PRECEDENCE + 2
        isEnabled = properties.dsn.isNotBlank()
    }
}

/**
 * Owns the Sentry SDK. Every event is rebuilt by [allowlistedEvent], and
 * [EventOnlyTransport] drops every other kind of data. Error tracking must never
 * affect startup or a request, so its own failures are contained here.
 */
@Component
class SentryErrorTracking(
    private val properties: ErrorTrackingProperties,
    private val clock: Clock,
) : SmartLifecycle {
    @Volatile
    private var running = false

    override fun start() {
        if (properties.dsn.isBlank()) {
            return
        }
        try {
            Sentry.init(::configure)
            running = true
            logger.info("Error tracking is enabled.")
        } catch (exception: RuntimeException) {
            // The message can quote the DSN, so log only the type.
            logger.warn("Error tracking is disabled: invalid configuration ({}).", exception.javaClass.simpleName)
            Sentry.close()
        }
    }

    override fun stop() {
        if (running) {
            running = false
            Sentry.close()
        }
    }

    override fun isRunning(): Boolean = running

    // Starts before the web server and stops after it, so failures while draining are still sent.
    override fun getPhase(): Int = Int.MIN_VALUE

    /** [request] is null for work that no request started, such as a scheduled job. */
    internal fun report(
        exception: Throwable,
        request: FailedRequest? = null,
    ) {
        if (!running) {
            return
        }
        try {
            val event = SentryEvent(exception).apply { level = SentryLevel.ERROR }
            Sentry.captureEvent(event, Hint().apply { request?.let { set(FAILED_REQUEST_HINT, it) } })
        } catch (failure: Throwable) {
            // Including errors: this must not replace the original failure of the request.
            logger.warn("Error tracking failed ({}).", failure.javaClass.simpleName)
        }
    }

    private fun configure(options: SentryOptions) {
        // The SDK swallows failures in this callback. The filters come first and the DSN last,
        // so a partly applied configuration cannot send anything.
        val budget = SentryEventBudget(clock)
        options.setBeforeSend { event, hint ->
            allowlistedEvent(event, hint, options)?.takeIf { budget.tryAcquire(it.failureSignature()) }
        }
        options.setTransportFactory { transportOptions, requestDetails ->
            EventOnlyTransport(AsyncHttpTransportFactory().create(transportOptions, requestDetails))
        }

        options.isAttachServerName = false
        options.isAttachThreads = false
        options.isSendModules = false
        options.maxBreadcrumbs = 0
        options.isEnableAutoSessionTracking = false
        options.isSendClientReports = false
        options.isEnableBackpressureHandling = false
        options.logs.isEnabled = false
        options.metrics.isEnabled = false
        options.openTelemetryMode = SentryOpenTelemetryMode.OFF
        options.isGlobalHubMode = true
        // SentryEventBudget limits repeats. The JVM can reuse one exception instance for
        // a hot failure, which SDK deduplication would hide even in a later window.
        options.isEnableDeduplication = false
        // Without a previous default handler the SDK would silence the usual stack trace.
        options.isPrintUncaughtStackTrace = true

        // This component closes the SDK. Keep the total below the container stop timeout.
        options.isEnableShutdownHook = false
        options.shutdownTimeoutMillis = SHUTDOWN_TIMEOUT_MILLIS
        options.flushTimeoutMillis = SHUTDOWN_TIMEOUT_MILLIS
        options.connectionTimeoutMillis = CONNECTION_TIMEOUT_MILLIS
        options.readTimeoutMillis = CONNECTION_TIMEOUT_MILLIS

        options.environment = properties.environment.ifBlank { DEFAULT_ENVIRONMENT }
        options.release = properties.release.ifBlank { null }
        options.dsn = properties.dsn.trim()
    }

    private companion object {
        val logger = LoggerFactory.getLogger(SentryErrorTracking::class.java)
        const val DEFAULT_ENVIRONMENT = "development"
        const val SHUTDOWN_TIMEOUT_MILLIS = 1_000L
        const val CONNECTION_TIMEOUT_MILLIS = 5_000
    }
}
