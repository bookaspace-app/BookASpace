package app.bookaspace.platform

import app.bookaspace.app.OpenTelemetrySetup
import app.bookaspace.http.TRACE_ID_HEADER
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.telemetry.inSpan
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.testing.BookingTimes.json
import app.bookaspace.testing.BookingTimes.midnight
import app.bookaspace.testing.ClerkTestIssuer
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.FakeGoogle
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.postJson
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest
import io.opentelemetry.proto.trace.v1.Span
import io.opentelemetry.proto.trace.v1.Span.SpanKind
import io.opentelemetry.proto.trace.v1.Status
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * What leaves the application for a collector, by the names of OpenTelemetry's semantic conventions. A hosted service (New Relic, for one) finds what to show by these, and
 * shows nothing, without an error, for what is not there.
 */
class TelemetryExportTests {
    /** The concatenated OTLP messages merge their repeated resourceSpans fields when parsed. */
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
        val spans: List<Span> get() = ExportTraceServiceRequest.parseFrom(traces.toByteArray(Charsets.ISO_8859_1))
            .resourceSpansList.flatMap { it.scopeSpansList }.flatMap { it.spansList }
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

    private class Factory(endpoint: String, extra: Map<String, String> = emptyMap()) : DatabaseApiFactory() {
        override val telemetryProperties = mapOf(
            "otel.exporter.otlp.traces.endpoint" to "$endpoint/v1/traces",
            "otel.exporter.otlp.metrics.endpoint" to "$endpoint/v1/metrics",
            "otel.exporter.otlp.protocol" to "http/protobuf",
        ) + extra
    }

    private fun Span.attribute(key: String) = attributesList.firstOrNull { it.key == key }?.value?.stringValue

    private fun List<Span>.trace(id: String) = filter { it.traceId.toByteArray().toHexString() == id }

    @Test
    fun `Requests, statements, calls to others and the JVM are exported, and the bot's token is not`() = runBlocking {
        Collector().use { collector ->
            // Starting registers the webhook, which is a call to Telegram, and stopping sends what has not been sent yet
            val traceId = "0123456789abcdef0123456789abcdef"
            val loginId = Factory(collector.endpoint).use {
                val client = it.createClientFor(Users.BOOKER)
                val response = client.get("/facility") {
                    header("traceparent", "00-$traceId-0123456789abcdef-01")
                }
                response.assertStatus(HttpStatusCode.OK)
                assertEquals(traceId, response.headers[TRACE_ID_HEADER])
                it.clearLoginCodes()
                val login = client.postJson("/auth/login", """{"phone":"${Users.BOOKER}"}""")
                login.assertStatus(HttpStatusCode.NoContent)
                it.clearLoginCodes()
                assertNotNull(login.headers[TRACE_ID_HEADER])
            }

            val spans = collector.spans
            val facility = spans.trace(traceId)
            val server = facility.single { it.kind == SpanKind.SPAN_KIND_SERVER }
            assertEquals("0123456789abcdef", server.parentSpanId.toByteArray().toHexString())
            assertEquals("GET /facility", server.name)
            assertEquals("/facility", server.attribute("http.route"))
            assertTrue(facility.any { it.name == "db.transaction" && it.parentSpanId == server.spanId })

            val login = spans.trace(loginId)
            val root = login.single { it.parentSpanId.isEmpty }
            assertEquals(SpanKind.SPAN_KIND_SERVER, root.kind)
            assertEquals("POST /auth/login", root.name)
            val children = login.filter { it.parentSpanId == root.spanId }
            assertTrue(children.any { it.kind == SpanKind.SPAN_KIND_CLIENT && it.attribute("server.address") == "api.telegram.org" })
            for (name in listOf("http.request.receive", "auth.otp.issue", "http.response.send")) assertTrue(children.any { it.name == name }, name)
            val transactions = children.filter { it.name == "db.transaction" }
            assertTrue(transactions.isNotEmpty())
            for (transaction in transactions) {
                assertEquals("committed", transaction.attribute("bookaspace.db.transaction.outcome"))
                val operations = login.filter { it.parentSpanId == transaction.spanId }.sortedBy { it.startTimeUnixNano }
                assertEquals("HikariDataSource.getConnection", operations.first().name)
                assertEquals("db.connection.set_autocommit", operations[1].name)
                assertTrue(operations.any { it.attribute("db.query.text") != null || it.attribute("db.statement") != null })
                assertEquals(listOf("COMMIT", "db.connection.release"), operations.takeLast(2).map { it.name })
            }
            assertFalse(spans.any { it.name == "db.transaction" && it.parentSpanId.isEmpty })
            assertFalse(spans.any { it.name == "outbox.poll" || "outbox_messages" in it.name })

            for (name in listOf("http.server.request.duration", "http.client.request.duration", "jvm.memory.used", "jvm.thread.count", "jvm.cpu.time", "bookaspace.db.transaction.duration")) {
                assertTrue(name in collector.metrics, "$name was not exported")
            }
            for (text in listOf("/facility", "db.transaction", "bookaspace.db.transaction.outcome", "db.system", "api.telegram.org")) assertTrue(text in collector.traces, "$text is not in the spans")
            for (sent in listOf(collector.traces, collector.metrics)) assertFalse("test-token" in sent, "The bot's token was exported")
        }
    }

    @Test
    fun `Sequential requests on a persistent connection each start a fresh server span`() {
        Collector().use { collector ->
            val ids = Factory(collector.endpoint).use { factory ->
                val health = HttpRequest.newBuilder(URI.create("${factory.app.baseUrl}/health")).build()
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build().use { client ->
                    List(5) {
                        val response = client.send(health, HttpResponse.BodyHandlers.ofString())
                        assertEquals(200, response.statusCode())
                        response.headers().firstValue(TRACE_ID_HEADER).orElseThrow()
                    }
                }
            }
            assertEquals(ids.size, ids.distinct().size)
            val spans = collector.spans
            for (id in ids) {
                val trace = spans.trace(id)
                val root = trace.single { it.parentSpanId.isEmpty }
                assertEquals("GET /health", root.name)
                assertEquals(SpanKind.SPAN_KIND_SERVER, root.kind)
                assertTrue(trace.any { it.name == "db.transaction" && it.parentSpanId == root.spanId })
            }
        }
    }

    @Test
    fun `Concurrent requests have independent roots and use route templates without identifiers or query strings`() = runBlocking {
        Collector().use { collector ->
            val paths = List(6) { UUID.randomUUID().toString() }
            val ids = Factory(collector.endpoint).use { factory ->
                val client = factory.createClientFor(Users.BOOKER)
                paths.map { path ->
                    async {
                        val response = client.get("/booking/$path?userPhone=private-value")
                        response.assertStatus(HttpStatusCode.NotFound)
                        assertNotNull(response.headers[TRACE_ID_HEADER])
                    }
                }.awaitAll()
            }
            assertEquals(paths.size, ids.distinct().size)
            val spans = collector.spans
            for (id in ids) {
                val trace = spans.trace(id)
                val root = trace.single { it.parentSpanId.isEmpty }
                assertEquals("GET /booking/{id}", root.name)
                assertTrue(trace.any { it.name == "db.transaction" && it.parentSpanId == root.spanId })
                assertTrue(trace.all { it == root || trace.any { parent -> parent.spanId == it.parentSpanId } })
            }
            assertFalse("private-value" in collector.traces)
            assertFalse(paths.any { it in collector.traces })
        }
    }

    @Test
    fun `Only a Clerk key cache miss produces a client span`() = runBlocking {
        Collector().use { collector ->
            val ids = ClerkTestIssuer().use { issuer ->
                Factory(collector.endpoint).use { factory ->
                    factory.useSetting("bookaspace.clerk.issuer", ClerkTestIssuer.ISSUER)
                    factory.useSetting("bookaspace.clerk.authorizedParties", ClerkTestIssuer.APP)
                    factory.useSetting("bookaspace.clerk.jwksUrl", issuer.jwksUrl)
                    val client = factory.createClient()
                    val token = issuer.token("user_${UUID.randomUUID()}")
                    List(2) {
                        val response = client.get("/me") { header(HttpHeaders.Authorization, "Bearer $token") }
                        response.assertStatus(HttpStatusCode.OK)
                        assertNotNull(response.headers[TRACE_ID_HEADER])
                    }
                }
            }
            val spans = collector.spans
            val fetch = spans.single { it.kind == SpanKind.SPAN_KIND_CLIENT && it.attribute("http.request.method") == "GET" }
            val first = spans.trace(ids.first()).single { it.kind == SpanKind.SPAN_KIND_SERVER }
            assertEquals("GET /me", first.name)
            assertEquals(first.spanId, fetch.parentSpanId)
        }
    }

    @Test
    fun `Booking notifications continue the HTTP trace after the dispatcher claims the messages`() = runBlocking {
        Collector().use { collector ->
            val id = Factory(collector.endpoint).use { factory ->
                factory.repos.tenants.saveCalendarConnection(CalendarConnection(factory.tenantId, FakeGoogle.MAIN_CALENDAR))
                val start = midnight(3).plusHours(8)
                val response = factory.createClientFor(Users.BOOKER).postJson(
                    "/booking",
                    """{"title":"Range","facilityName":"Field","startDateTime":"${json(start)}","endDateTime":"${json(start.plusHours(1))}"}""",
                )
                response.assertStatus(HttpStatusCode.Created)
                withTimeout(10_000) {
                    while (factory.repos.outbox.forTenant(factory.tenantId).count { it.status == OutboxStatus.Done } < 2) delay(25)
                }
                assertNotNull(response.headers[TRACE_ID_HEADER])
            }

            val booking = collector.spans.trace(id)
            assertEquals("POST /booking", booking.single { it.parentSpanId.isEmpty }.name)
            val enqueued = booking.filter { it.kind == SpanKind.SPAN_KIND_PRODUCER }
            val handled = booking.filter { it.kind == SpanKind.SPAN_KIND_CONSUMER }
            assertEquals(2, handled.size)
            assertEquals(enqueued.map { it.spanId }.toSet(), handled.map { it.parentSpanId }.toSet())
            for (consumer in handled) {
                val children = booking.filter { it.parentSpanId == consumer.spanId }
                assertTrue(children.any { it.name == "db.transaction" })
                val host = if (consumer.attribute("bookaspace.outbox.type") == "telegram.booking") "api.telegram.org" else "www.googleapis.com"
                assertTrue(children.any { it.kind == SpanKind.SPAN_KIND_CLIENT && it.attribute("server.address") == host }, host)
            }
            assertFalse(FakeGoogle.MAIN_CALENDAR in collector.traces)
            assertFalse("test-token" in collector.traces)
        }
    }

    @Test
    fun `Polling can be inspected separately and a retried transaction shows rollback and backoff`() = runBlocking {
        Collector().use { collector ->
            Factory(collector.endpoint, mapOf("bookaspace.trace.polling" to "true")).use { factory ->
                val core = factory.app.core
                core.metrics.tracer.inSpan("test.retry") {
                    var attempts = 0
                    core.db.transaction(retry = true) {
                        core.db.ping()
                        if (++attempts == 1) error("Write conflict")
                    }
                }
            }
            val spans = collector.spans
            val polls = spans.filter { it.name == "outbox.poll" && it.parentSpanId.isEmpty }
            assertTrue(spans.any { it.name == "db.transaction" && polls.any { poll -> poll.spanId == it.parentSpanId } })
            val retry = spans.single { it.name == "test.retry" }
            val attempts = spans.filter { it.parentSpanId == retry.spanId }.sortedBy { it.startTimeUnixNano }
            assertEquals(listOf("db.transaction", "db.retry.backoff", "db.transaction"), attempts.map { it.name })
            assertEquals(Status.StatusCode.STATUS_CODE_ERROR, attempts.first().status.code)
            assertTrue(spans.any { it.name == "ROLLBACK" && it.parentSpanId == attempts.first().spanId })
            assertTrue(spans.any { it.name == "COMMIT" && it.parentSpanId == attempts.last().spanId })
        }
    }
}
