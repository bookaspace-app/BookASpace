package app.bookaspace.app

import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** That the addresses of what is called, which have secrets in them, are not sent with the spans. */
class UrlTrimmingSpanExporterTests {
    private fun exported(record: (io.opentelemetry.api.trace.Span) -> Unit): SpanData {
        val sent = InMemorySpanExporter.create()
        SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(UrlTrimmingSpanExporter(sent))).build().use { provider ->
            val span = provider.get("test").spanBuilder("POST").startSpan()
            record(span)
            span.end()
            return sent.finishedSpanItems.single()
        }
    }

    @Test
    fun `An address is cut to its host, and the rest is as it was`() {
        val span = exported {
            it.setAttribute("url.full", "https://api.telegram.org/bot123:secret/sendMessage?a=b")
            it.setAttribute("server.address", "api.telegram.org")
            it.setAttribute("http.response.status_code", 200)
        }

        assertEquals(
            mapOf("url.full" to "https://api.telegram.org", "server.address" to "api.telegram.org", "http.response.status_code" to 200L),
            span.attributes.asMap().mapKeys { it.key.key },
        )
    }

    @Test
    fun `An address in an exception, its cause or the status is cut too`() {
        val url = "https://www.googleapis.com:443/calendar/v3/calendars/somebody%40example.com/events"
        val span = exported {
            it.recordException(IllegalStateException("Failed", IOException("Request timeout has expired [url=$url, request_timeout=30000 ms]")))
            it.setStatus(StatusCode.ERROR, "No answer from $url")
        }

        val event = span.events.single().attributes.asMap().mapKeys { it.key.key }
        val trace = event.getValue("exception.stacktrace") as String
        assertTrue("[url=https://www.googleapis.com:443, request_timeout=30000 ms]" in trace, trace)
        assertFalse("somebody" in trace, trace)
        assertEquals("Failed", event["exception.message"])
        assertEquals("No answer from https://www.googleapis.com:443", span.status.description)
        assertEquals(StatusCode.ERROR, span.status.statusCode)
    }
}
