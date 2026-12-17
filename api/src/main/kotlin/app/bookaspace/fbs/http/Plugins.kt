package app.bookaspace.fbs.http

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.app.OpenTelemetrySetup
import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.json.ApiJson
import app.bookaspace.fbs.json.RequestBinder
import app.bookaspace.fbs.ratelimiting.TrustedForwardedHeaders
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.serialization.Configuration as SerializationConfiguration
import io.ktor.serialization.ContentConverter
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.requestvalidation.RequestValidationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.routing.IgnoreTrailingSlash
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.util.reflect.TypeInfo
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.charsets.Charset
import io.ktor.utils.io.readRemaining
import io.opentelemetry.api.trace.Span
import io.opentelemetry.instrumentation.ktor.v3_0.KtorServerTelemetry
import java.security.SecureRandom
import java.util.concurrent.CancellationException
import kotlinx.io.readString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.serializer
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.fbs.http.Plugins")

/**
 * The plugins that are around every endpoint, in the order a request goes through them:
 *
 * 1. The client's address and scheme behind a proxy, believed only from a proxy in a private range ([TrustedForwardedHeaders]).
 * 2. OpenTelemetry's Ktor instrumentation (a span and `http.server.request.duration`), when the metrics are OpenTelemetry's.
 * 3. [CallId]: the id of the request's trace in the `X-Fbs-Trace-Id` header of every response, which is also the `traceId` of the problem details.
 * 4. The read-only mode of a move: nothing can be changed.
 * 5. Compression of JSON, and CORS.
 * 6. The JSON the API speaks, request validation and the problem details that every refusal is answered with.
 *
 * Authentication and the rate limits are installed after these (see [installAuthentication] and [installRateLimits]), and are what routes name.
 */
fun Application.installPlatformPlugins(core: CoreServices) {
    val config = core.config
    val forwarded = TrustedForwardedHeaders.from(config, core.overrides.remoteAddress)
    intercept(ApplicationCallPipeline.Setup) { forwarded.apply(call) }

    OpenTelemetrySetup.openTelemetryOf(core.metrics)?.let { telemetry -> install(KtorServerTelemetry) { setOpenTelemetry(telemetry) } }

    install(CallId) {
        generate { newTraceId() }
        retrieve { call -> call.request.headers["traceparent"]?.let(::traceIdOf) ?: Span.current().spanContext.takeIf { it.isValid }?.traceId }
        replyToHeader(TRACE_ID_HEADER)
    }

    install(readOnly(config))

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
    // Whether or not it was compressed, what it is depends on what was asked for: caches have to know
    sendPipeline.intercept(ApplicationSendPipeline.After) { content ->
        val type = (content as? OutgoingContent)?.contentType
        if (type != null && type.match(ContentType.Application.Json) || type?.match("application/problem+json") == true) {
            if (context.response.headers.values(HttpHeaders.Vary).none { it.contains(HttpHeaders.AcceptEncoding, ignoreCase = true) }) {
                context.response.headers.append(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
            }
        }
    }

    install(CORS) {
        allowCredentials = true
        allowNonSimpleContentTypes = true
        allowHeaders { true }
        anyMethod()
        for (origin in corsOrigins(config)) {
            val scheme = origin.substringBefore("://")
            allowHost(origin.substringAfter("://"), schemes = listOf(scheme))
        }
    }

    install(IgnoreTrailingSlash)
    install(ContentNegotiation) { register(ContentType.Application.Json, ApiJsonConverter) }
    installProblems()
}

const val TRACE_ID_HEADER = "X-Fbs-Trace-Id"

/** The origins the web app can be at, in the configuration's environment. A `*.` in front of a host is any subdomain of it. */
internal fun corsOrigins(config: Configuration): List<String> =
    if (config.isDevelopment) {
        listOf("http://localhost:3000", "https://*.asse.devtunnels.ms")
    } else {
        listOf("https://*.3sib-fbs.pages.dev", "https://3sib-fbs.pages.dev", "https://bookaspace.app")
    }

private val random = SecureRandom()
private val traceparent = Regex("""^00-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$""")

private fun newTraceId(): String {
    val bytes = ByteArray(16)
    do {
        random.nextBytes(bytes)
    } while (bytes.all { it == 0.toByte() })
    return bytes.joinToString("") { "%02x".format(it) }
}

/** The trace of a valid W3C `traceparent` header, or null. */
private fun traceIdOf(header: String): String? = traceparent.matchEntire(header.trim())?.groupValues?.get(1)?.takeIf { id -> id.any { it != '0' } }

/**
 * With `Maintenance:ReadOnly=true`, everything can be read and nothing can be changed, so the data can be moved without anything being made in the old place after
 * it was copied. Changes are refused with a 503 that says to try again. Telegram keeps the updates it sent to the bot and delivers them later: a response it treats
 * as final would drop them.
 */
private fun readOnly(config: Configuration) =
    createApplicationPlugin("ReadOnly") {
        val on = config.getBoolean("Maintenance:ReadOnly", false)
        onCall { call ->
            val method = call.request.local.method
            // The browser's check before a change (OPTIONS) changes nothing
            if (on && method != HttpMethod.Get && method != HttpMethod.Head && method != HttpMethod.Options) {
                call.response.header(HttpHeaders.RetryAfter, "60")
                call.respondBytes(READ_ONLY_BODY.toByteArray(Charsets.UTF_8), ContentType.parse("application/problem+json"), HttpStatusCode.ServiceUnavailable)
            }
        }
    }

private const val READ_ONLY_BODY =
    """{"type":"https://tools.ietf.org/html/rfc9110#section-15.6.4","title":"The service is being moved","status":503,"detail":"Nothing can be changed for a few minutes. Please try again shortly."}"""

/** JSON as the API writes it (see [ApiJson]): kotlinx.serialization, with System.Text.Json's escaping. */
object ApiJsonConverter : ContentConverter {
    override suspend fun serialize(contentType: ContentType, charset: Charset, typeInfo: TypeInfo, value: Any?): OutgoingContent? {
        val type = typeInfo.kotlinType ?: return null
        val text = ApiJson.encode(ApiJson.writer.serializersModule.serializer(type), value)
        return TextContent(text, ContentType.Application.Json.withCharset(Charsets.UTF_8))
    }

    override suspend fun deserialize(charset: Charset, typeInfo: TypeInfo, content: ByteReadChannel): Any? {
        val type = typeInfo.kotlinType ?: return null
        val text = content.readRemaining().readString(charset)
        return ApiJson.reader.decodeFromString(ApiJson.reader.serializersModule.serializer(type), text)
    }
}

/**
 * Every refusal is answered the way the web app reads it: [Refusal] and [Invalid] as problem details with their codes, what [RequestValidation] finds wrong with a
 * request (400), a body that is not what the request class says (400), a body that is not JSON (415), and anything else that gets out of an endpoint as a 500 with
 * nothing in it, and logged. A 429 from the rate limiter gets its body.
 */
fun Application.installProblems() {
    install(StatusPages) {
        exception<Refusal> { call, e -> call.respondProblemDetails(e.status, listOf(ValidationFailure(e.field ?: GENERAL_ERRORS, e.detail, e.code))) }
        exception<Invalid> { call, e -> call.respondProblemDetails(e.status, e.failures) }
        exception<RequestValidationException> { call, e -> call.respondProblemDetails(400, e.reasons.map(ValidationFailure::decode)) }
        exception<io.ktor.server.plugins.UnsupportedMediaTypeException> { call, _ -> call.respond(HttpStatusCode.UnsupportedMediaType) }
        exception<io.ktor.server.plugins.CannotTransformContentToTypeException> { call, _ -> call.respond(HttpStatusCode.UnsupportedMediaType) }
        exception<io.ktor.server.plugins.BadRequestException> { call, e -> call.respondProblemDetails(400, listOf(badRequest(e))) }
        exception<SerializationException> { call, e -> call.respondProblemDetails(400, listOf(badRequest(e))) }
        exception<Throwable> { call, e ->
            if (e is CancellationException) throw e
            log.error("Unhandled exception in {} {}", call.request.local.method.value, call.request.local.uri, e)
            if (!call.response.isCommitted) call.respond(HttpStatusCode.InternalServerError)
        }
        status(HttpStatusCode.TooManyRequests) { call, _ ->
            call.respondBytes(RATE_LIMITED.toByteArray(Charsets.UTF_8), ContentType.parse("application/problem+json"), HttpStatusCode.TooManyRequests)
        }
    }
}

private fun badRequest(e: Throwable): ValidationFailure {
    // What the serializer says is about the request's class, which is ours; the reason of a BadRequest wraps it
    val cause = generateSequence(e) { it.cause }.last()
    return ValidationFailure(RequestBinder.SERIALIZER_ERRORS, cause.message ?: "The request could not be read.")
}

private const val RATE_LIMITED = """{"title":"Too many requests","status":429,"detail":"Wait a little and try again.","code":"rate-limited"}"""
