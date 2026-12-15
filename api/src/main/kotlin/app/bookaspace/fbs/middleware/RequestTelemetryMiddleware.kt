package app.bookaspace.fbs.middleware

import app.bookaspace.fbs.http.Middleware
import app.bookaspace.fbs.http.clientScheme
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import io.ktor.util.AttributeKey
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import kotlinx.coroutines.CancellationException

/**
 * What the ASP.NET Core instrumentation did for the requests: a server span for each, which is the trace the caller started if it sent a `traceparent`,
 * and `http.server.request.duration`. The health checks (`/health` and `/alive`) are left out of the traces, so that the platform asking every few
 * seconds doesn't fill them.
 */
class RequestTelemetryMiddleware(openTelemetry: OpenTelemetry) : Middleware {
    private val tracer = openTelemetry.getTracer("Fbs.WebApi")
    private val propagator = openTelemetry.propagators.textMapPropagator
    private val duration =
        openTelemetry.getMeter("Microsoft.AspNetCore.Hosting").histogramBuilder("http.server.request.duration").setUnit("s")
            .setDescription("Duration of HTTP server requests.").setExplicitBucketBoundariesAdvice(listOf(0.005, 0.01, 0.025, 0.05, 0.075, 0.1, 0.25, 0.5, 0.75, 1.0, 2.5, 5.0, 7.5, 10.0)).build()

    private val getter =
        object : TextMapGetter<ApplicationCall> {
            @Suppress("OVERRIDE_DEPRECATION")
            override fun keys(carrier: ApplicationCall): Iterable<String> = carrier.request.headers.names()

            override fun get(carrier: ApplicationCall?, key: String): String? = carrier?.request?.headers?.get(key)
        }

    override suspend fun handle(call: ApplicationCall, next: suspend () -> Unit) {
        val path = call.request.path()
        val started = System.nanoTime()
        val method = call.request.local.method.value
        val span =
            if (path.startsWith("/health", ignoreCase = true) || path.startsWith("/alive", ignoreCase = true)) {
                null
            } else {
                tracer.spanBuilder(method).setSpanKind(SpanKind.SERVER).setParent(propagator.extract(Context.root(), call, getter)).startSpan()
                    // Nothing is made of a span while nothing exports them (there is no OTLP endpoint), and then its trace is nothing
                    .also { if (it.spanContext.isValid) call.attributes.put(TRACE_ID, it.spanContext.traceId) }
            }

        span?.setAttribute("http.request.method", method)
        span?.setAttribute("url.path", path)
        span?.setAttribute("url.scheme", call.clientScheme)
        var failure: Throwable? = null
        try {
            next()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            val status = if (failure != null) 500 else call.response.status()?.value ?: 200
            span?.setAttribute("http.response.status_code", status.toLong())
            if (status >= 500) span?.setStatus(StatusCode.ERROR)
            failure?.let { span?.recordException(it) }
            span?.end()
            duration.record(
                (System.nanoTime() - started) / 1e9,
                Attributes.builder()
                    .put("http.request.method", method)
                    .put("url.scheme", call.clientScheme)
                    .put("http.response.status_code", status.toLong())
                    .build(),
            )
        }
    }

    companion object {
        /** The id of the trace of the request, for the header that says it, when it is one of OpenTelemetry's. */
        val TRACE_ID = AttributeKey<String>("fbs.trace.id")
    }
}
