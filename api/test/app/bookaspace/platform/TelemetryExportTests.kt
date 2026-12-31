package app.bookaspace.platform

import app.bookaspace.app.OpenTelemetrySetup
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * What leaves the application for a collector, by the names of OpenTelemetry's semantic conventions. A hosted service (New Relic, for one) finds what to show by these, and
 * shows nothing, without an error, for what is not there.
 */
class TelemetryExportTests {
    /** A collector: what it was sent, by path. The messages are Protobuf, in which text is as it is, so a name can be looked for without decoding them. */
    private class Collector : AutoCloseable {
        private val received = ConcurrentHashMap<String, String>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val body = exchange.requestBody.readBytes().toString(Charsets.ISO_8859_1)
                received.merge(exchange.requestURI.path, body, String::plus)
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            start()
        }

        val endpoint = "http://127.0.0.1:${server.address.port}"
        val logs: String get() = received["/v1/logs"].orEmpty()
        val traces: String get() = received["/v1/traces"].orEmpty()
        val metrics: String get() = received["/v1/metrics"].orEmpty()

        override fun close() = server.stop(0)
    }

    @Test
    fun `a logs-only endpoint receives INFO and excludes DEBUG`() {
        Collector().use { collector ->
            val properties = mapOf(
                "otel.logs.exporter" to "otlp",
                "otel.exporter.otlp.logs.endpoint" to "${collector.endpoint}/v1/logs",
                "otel.exporter.otlp.protocol" to "http/protobuf",
            )
            OpenTelemetrySetup.create(properties).second.use {
                val logger = org.slf4j.LoggerFactory.getLogger("app.bookaspace.probe")
                logger.info("otel-info-probe")
                logger.debug("otel-debug-probe")
            }

            assertTrue("otel-info-probe" in collector.logs)
            assertFalse("otel-debug-probe" in collector.logs)
        }
    }

    private class Factory(endpoint: String) : DatabaseApiFactory() {
        override val telemetryProperties = mapOf(
            "otel.exporter.otlp.traces.endpoint" to "$endpoint/v1/traces",
            "otel.exporter.otlp.metrics.endpoint" to "$endpoint/v1/metrics",
            "otel.exporter.otlp.protocol" to "http/protobuf",
        )
    }

    @Test
    fun `Requests, statements, calls to others and the JVM are exported, and the bot's token is not`() = runBlocking {
        Collector().use { collector ->
            // Starting registers the webhook, which is a call to Telegram, and stopping sends what has not been sent yet
            val traceId = "0123456789abcdef0123456789abcdef"
            Factory(collector.endpoint).use {
                it.createClientFor(Users.BOOKER).get("/facility") {
                    header("traceparent", "00-$traceId-0123456789abcdef-01")
                }.assertStatus(HttpStatusCode.OK)
            }

            // OTLP encodes the trace ID as 16 bytes at the start of each span.
            val id = traceId.hexToByteArray().toString(Charsets.ISO_8859_1)
            val spans = collector.traces.split("\u000a\u0010$id").drop(1)
            assertTrue(spans.size >= 3, "Expected request, transaction and JDBC spans on the incoming trace")

            for (name in listOf("http.server.request.duration", "http.client.request.duration", "jvm.memory.used", "jvm.thread.count", "jvm.cpu.time", "bookaspace.db.transaction.duration")) {
                assertTrue(name in collector.metrics, "$name was not exported")
            }
            for (text in listOf("/facility", "db.transaction", "bookaspace.db.transaction.outcome", "db.system", "api.telegram.org")) assertTrue(text in collector.traces, "$text is not in the spans")
            for (sent in listOf(collector.traces, collector.metrics)) assertFalse("test-token" in sent, "The bot's token was exported")
        }
    }
}
