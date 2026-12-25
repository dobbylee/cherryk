package io.github.dobbylee.cherryk.support

import com.sun.net.httpserver.HttpServer
import io.sentry.Sentry
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream

/** Loopback stand-in for Sentry that keeps the exact envelopes the SDK sent. */
class SentryCollector : AutoCloseable {
    private val received = CopyOnWriteArrayList<String>()
    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                received += GZIPInputStream(exchange.requestBody).readAllBytes().decodeToString()
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            start()
        }

    val dsn = "http://public-key@127.0.0.1:${server.address.port}/42"

    /** Waits for the SDK to hand over queued envelopes, so an empty result means nothing was sent. */
    fun drain(): List<SentryEnvelopeText> {
        Sentry.flush(5_000)
        return received.map(::SentryEnvelopeText).also { received.clear() }
    }

    override fun close() = server.stop(0)
}

class SentryEnvelopeText(
    val raw: String,
) {
    private val lines = raw.lines().filter(String::isNotBlank)
    val header: JsonNode = objectMapper.readTree(lines.first())
    val itemTypes: List<String> =
        lines.drop(1).chunked(2).map { (itemHeader, _) -> objectMapper.readTree(itemHeader)["type"].stringValue() }

    /** Fails unless the envelope holds exactly one item. */
    val event: JsonNode
        get() = objectMapper.readTree(lines.drop(1).chunked(2).single()[1])

    val exceptionTypes: List<String>
        get() = event["exception"]["values"].values().map { it["type"].stringValue() }

    fun tag(name: String): String? = event["tags"]?.get(name)?.stringValue()

    private companion object {
        val objectMapper = jacksonObjectMapper()
    }
}
