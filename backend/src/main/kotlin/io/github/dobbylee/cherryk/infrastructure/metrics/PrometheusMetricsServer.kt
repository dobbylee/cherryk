package io.github.dobbylee.cherryk.infrastructure.metrics

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.prometheus.metrics.exporter.httpserver.HTTPServer
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component

@ConfigurationProperties("cherryk.metrics.server")
data class MetricsServerProperties(
    val address: String = "127.0.0.1",
    val port: Int = 9464,
)

@Configuration
@EnableConfigurationProperties(MetricsServerProperties::class)
class MetricsServerConfiguration

/**
 * Serves Prometheus metrics on a separate port. The public proxy only reaches
 * the application port, so metrics stay inside the container network and the
 * application port keeps exposing nothing but health.
 */
@Component
class PrometheusMetricsServer(
    private val registry: ObjectProvider<PrometheusMeterRegistry>,
    private val properties: MetricsServerProperties,
) : SmartLifecycle {
    @Volatile
    private var server: HTTPServer? = null

    internal val port: Int?
        get() = server?.port

    override fun start() {
        // Metrics export is disabled in most tests, which removes the registry.
        val prometheus = registry.ifAvailable ?: return
        server =
            HTTPServer
                .builder()
                .hostname(properties.address)
                .port(properties.port)
                .registry(prometheus.prometheusRegistry)
                .buildAndStart()
    }

    override fun stop() {
        server?.close()
        server = null
    }

    override fun isRunning(): Boolean = server != null
}
