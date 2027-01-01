package app.bookaspace.http

import app.bookaspace.app.CoreServices
import app.bookaspace.json.AppJson
import app.bookaspace.telemetry.measure
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders
import io.ktor.server.application.call
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.CannotTransformContentToTypeException
import io.ktor.server.plugins.UnsupportedMediaTypeException
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.generate
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.requestvalidation.RequestValidationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.IgnoreTrailingSlash
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.path
import io.ktor.server.request.ApplicationReceivePipeline
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.opentelemetry.api.trace.Span
import io.opentelemetry.context.Context
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerRoute
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerRouteSource
import io.opentelemetry.instrumentation.ktor.v3_0.KtorServerTelemetry
import java.util.concurrent.CancellationException
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.http.Plugins")

/**
 * The plugins that are around every endpoint, in the order a request goes through them:
 *
 * 1. The client's address and scheme behind a proxy, when `TRUST_PROXY_HEADERS` is on (`XForwardedHeaders`).
 * 2. OpenTelemetry's Ktor instrumentation (a span and `http.server.request.duration`), when the metrics are OpenTelemetry's.
 * 3. [CallId]: the id of the request's trace in the `X-BookASpace-Trace-Id` header of every response, which is also the `traceId` of the problem details.
 * 4. The read-only mode of a move: nothing can be changed.
 * 5. Compression of JSON, and CORS.
 * 6. The JSON the API speaks, request validation and the problem details that every refusal is answered with.
 *
 * Authentication and the rate limits are installed after these (see [installAuthentication] and [installRateLimits]), and are what routes name.
 */
fun Application.installPlatformPlugins(core: CoreServices) {
    val settings = core.settings
    // The proxy adds the address it saw to the end of `X-Forwarded-For`; what is before it is what the client said
    if (settings.trustProxyHeaders) install(XForwardedHeaders) { useLastProxy() }

    core.metrics.openTelemetry?.let { telemetry ->
        install(KtorServerTelemetry) { setOpenTelemetry(telemetry) }
        // Ktor's route.toString() also includes authentication and rate-limit selectors.
        monitor.subscribe(RoutingRoot.RoutingCallStarted) { call ->
            HttpServerRoute.update(Context.current(), HttpServerRouteSource.CONTROLLER, call.route.path)
        }
        val tracer = core.metrics.tracer
        receivePipeline.intercept(ApplicationReceivePipeline.Before) {
            tracer.measure("http.request.receive") { proceed() }
        }
        sendPipeline.intercept(ApplicationSendPipeline.Before) {
            tracer.measure("http.response.send") { proceed() }
        }
    }

    install(CallId) {
        // The trace of the span when OpenTelemetry's plugin made one, which carries on the caller's `traceparent`
        retrieve { Span.current().spanContext.takeIf { it.isValid }?.traceId }
        generate(32, "0123456789abcdef")
        replyToHeader(TRACE_ID_HEADER)
    }

    install(readOnly(settings.readOnly))

    install(Compression) {
        val json = arrayOf(ContentType.Application.Json, ContentType.parse("application/problem+json"))
        gzip {
            priority = 1.0
            matchContentType(*json)
            minimumSize(0)
        }
        deflate {
            priority = 0.9
            matchContentType(*json)
            minimumSize(0)
        }
    }
    // Compression only says `Vary: Accept-Encoding` on what it compresses, and what is sent to a client that doesn't ask for it depends on the header just as much
    sendPipeline.intercept(ApplicationSendPipeline.After) { content ->
        val vary = context.response.headers.values(HttpHeaders.Vary)
        if ((content as? OutgoingContent)?.contentType?.match(ContentType.Application.Any) == true && vary.none { it.contains(HttpHeaders.AcceptEncoding, ignoreCase = true) }) {
            context.response.headers.append(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
        }
    }

    install(CORS) {
        allowCredentials = true
        allowNonSimpleContentTypes = true
        allowHeaders { true }
        anyMethod()
        for (origin in settings.corsOriginList) {
            val scheme = origin.substringBefore("://")
            allowHost(origin.substringAfter("://"), schemes = listOf(scheme))
        }
    }

    install(IgnoreTrailingSlash)
    install(ContentNegotiation) { json(AppJson) }
    installProblems()
}

const val TRACE_ID_HEADER = "X-BookASpace-Trace-Id"

/**
 * With `READ_ONLY=true`, everything can be read and nothing can be changed, so the data can be moved without anything being made in the old place after
 * it was copied. Changes are refused with a 503 that says to try again. Telegram keeps the updates it sent to the bot and delivers them later: a response it treats
 * as final would drop them.
 */
private fun readOnly(on: Boolean) =
    createApplicationPlugin("ReadOnly") {
        onCall { call ->
            val method = call.request.local.method
            // The browser's check before a change (OPTIONS) changes nothing
            if (on && method != HttpMethod.Get && method != HttpMethod.Head && method != HttpMethod.Options) {
                call.response.header(HttpHeaders.RetryAfter, "60")
                call.respondProblem(503, "The service is being moved", "Nothing can be changed for a few minutes. Please try again shortly.", "read-only")
            }
        }
    }

/**
 * Every refusal is answered the way the web app reads it: [Refusal] and [Invalid] with their codes, what [RequestValidation] finds wrong with a
 * request (400), a body that is not what the request class says (400), a body that is not JSON (415), and anything else that gets out of an endpoint as a 500 with
 * nothing in it, and logged. A 429 from the rate limiter gets its body.
 */
fun Application.installProblems() {
    install(StatusPages) {
        exception<Refusal> { call, e -> call.respondProblem(e.status, listOf(ProblemError(e.field ?: GENERAL_ERRORS, e.detail, e.code))) }
        exception<Invalid> { call, e -> call.respondProblem(e.status, e.errors) }
        exception<RequestValidationException> { call, e -> call.respondProblem(400, e.reasons.map(::decodeReason)) }
        exception<UnsupportedMediaTypeException> { call, _ -> call.respond(HttpStatusCode.UnsupportedMediaType) }
        exception<CannotTransformContentToTypeException> { call, _ -> call.respond(HttpStatusCode.UnsupportedMediaType) }
        exception<BadRequestException> { call, e -> call.respondProblem(400, listOf(badRequest(e))) }
        exception<SerializationException> { call, e -> call.respondProblem(400, listOf(badRequest(e))) }
        exception<Throwable> { call, e ->
            if (e is CancellationException) throw e
            log.error("Unhandled exception in {} {}", call.request.local.method.value, call.request.local.uri, e)
            if (!call.response.isCommitted) call.respond(HttpStatusCode.InternalServerError)
        }
        status(HttpStatusCode.TooManyRequests) { call, _ -> call.respondProblem(429, "Too many requests", "Wait a little and try again.", "rate-limited") }
    }
}

private fun badRequest(e: Throwable): ProblemError {
    // What the serializer says is about the request's class, which is ours; the reason of a BadRequest wraps it
    val cause = generateSequence(e) { it.cause }.last()
    return ProblemError("serializerErrors", cause.message ?: "The request could not be read.")
}
