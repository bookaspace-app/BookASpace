package app.bookaspace.app

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.AttributeType
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.data.DelegatingSpanData
import io.opentelemetry.sdk.trace.data.EventData
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.data.StatusData
import io.opentelemetry.sdk.trace.export.SpanExporter

/**
 * Cuts every address in a span down to its scheme and host before it is sent. The addresses that are called have in them what must not leave: Telegram's has the
 * bot's token, and Google's the ID of a calendar, which can be somebody's email address. They are in `url.full`, and in the messages and stack traces of exceptions
 * (Ktor's timeouts name the address), so all of a span's text is looked at.
 */
internal class UrlTrimmingSpanExporter(private val delegate: SpanExporter) : SpanExporter {
    override fun export(spans: Collection<SpanData>): CompletableResultCode = delegate.export(spans.map(::Trimmed))

    override fun flush(): CompletableResultCode = delegate.flush()

    override fun shutdown(): CompletableResultCode = delegate.shutdown()

    override fun toString(): String = "UrlTrimmingSpanExporter($delegate)"

    private class Trimmed(span: SpanData) : DelegatingSpanData(span) {
        // The matched http.route is safe. The actual path and query may contain a phone number or invite token.
        private val attributes = if (span.kind == SpanKind.SERVER) {
            val safe = span.attributes.toBuilder().remove(AttributeKey.stringKey("url.path")).remove(AttributeKey.stringKey("url.query"))
            trim(safe.build())
        } else {
            trim(span.attributes)
        }
        private val events = span.events.map { EventData.create(it.epochNanos, it.name, trim(it.attributes), it.totalAttributeCount) }
        private val status = span.status.let { StatusData.create(it.statusCode, trim(it.description)) }

        override fun getAttributes(): Attributes = attributes

        override fun getEvents(): List<EventData> = events

        override fun getStatus(): StatusData = status
    }

    companion object {
        /** The scheme and host, and then what is cut: up to a space, a quote, or what Ktor puts around an address in a message. */
        private val ADDRESS = Regex("""(https?://[^/?#\s"'\],]+)[/?#][^\s"'\],]*""")

        /** The [text] with every address in it cut to its scheme and host. */
        fun trim(text: String): String = if ("://" in text) ADDRESS.replace(text, "$1") else text

        private fun trim(attributes: Attributes): Attributes {
            if (attributes.asMap().values.none { it is String && "://" in it }) return attributes
            val builder = attributes.toBuilder()
            attributes.forEach { key, value ->
                if (key.type == AttributeType.STRING) builder.put(AttributeKey.stringKey(key.key), trim(value as String))
            }
            return builder.build()
        }
    }
}
