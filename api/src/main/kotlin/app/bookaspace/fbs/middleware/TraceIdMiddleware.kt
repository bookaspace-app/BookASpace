package app.bookaspace.fbs.middleware

import app.bookaspace.fbs.http.Middleware
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import java.security.SecureRandom

/**
 * Puts the id of the request's trace in the `X-Fbs-Trace-Id` header of every response, so that whoever reports a problem can say which request it was
 * and it can be found in the logs and traces. It is the trace the caller started if it sent a valid W3C `traceparent` header (as the
 * `Activity` of ASP.NET does; with OpenTelemetry on, it is the id of the request's span, which is in that trace), and a new one otherwise: 32 lower-case hexadecimal characters.
 */
class TraceIdMiddleware : Middleware {
    override suspend fun handle(call: ApplicationCall, next: suspend () -> Unit) {
        call.response.header("X-Fbs-Trace-Id", call.attributes.getOrNull(RequestTelemetryMiddleware.TRACE_ID) ?: traceIdOf(call.request.headers["traceparent"]))
        next()
    }

    companion object {
        private val random = SecureRandom()
        private val traceparent = Regex("""^00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$""")

        /** The trace of a `traceparent` header, or a new one. */
        fun traceIdOf(traceparentHeader: String?): String {
            val inherited = traceparentHeader?.let { traceparent.matchEntire(it.trim())?.groupValues?.get(1) }
            if (inherited != null && inherited.any { it != '0' }) return inherited
            val bytes = ByteArray(16)
            do {
                random.nextBytes(bytes)
            } while (bytes.all { it == 0.toByte() })
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
