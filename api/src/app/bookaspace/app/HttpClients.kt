package app.bookaspace.app

import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.measure
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.instrumentation.ktor.v3_0.KtorClientTelemetry
import kotlinx.serialization.json.Json

/**
 * The HTTP clients the application talks to the world with. In the application they have a timeout (30 seconds for a request) and retries (3, with exponential backoff, for a server error or an
 * exception). A test that gives an engine gets a client on it with none of that, so a failure is seen once.
 *
 * With an OpenTelemetry, each request is a span and is timed in `http.client.request.duration`. The addresses have secrets in them (the bot's token), so only
 * their host is kept, see [UrlTrimmingSpanExporter].
 */
internal object HttpClients {
    /** What is sent to Telegram and Google and what comes back: names that are not in a class are ignored, and a null is left out. */
    internal val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun create(engine: HttpClientEngine?, openTelemetry: OpenTelemetry? = null): HttpClient =
        if (engine != null) {
            HttpClient(engine) {
                expectSuccess = false
                telemetry(openTelemetry)
                install(ContentNegotiation) { json(json) }
            }
        } else {
            HttpClient(CIO) {
                expectSuccess = false
                telemetry(openTelemetry)
                install(ContentNegotiation) { json(json) }
                install(HttpTimeout) {
                    requestTimeoutMillis = 30_000
                    connectTimeoutMillis = 10_000
                }
                install(HttpRequestRetry) {
                    maxRetries = 3
                    retryOnServerErrors(maxRetries = 3)
                    retryOnException(maxRetries = 3, retryOnTimeout = true)
                    exponentialDelay()
                    openTelemetry?.getTracer(BookASpaceMetrics.METER_NAME)?.let { tracer ->
                        delay { millis ->
                            tracer.measure("http.retry.backoff") { kotlinx.coroutines.delay(millis) }
                        }
                    }
                }
            }
        }

    private fun HttpClientConfig<*>.telemetry(openTelemetry: OpenTelemetry?) {
        if (openTelemetry == null) return
        install(KtorClientTelemetry) {
            setOpenTelemetry(openTelemetry)
            // Here as well as in the exporter of the spans, since the duration's exemplars have the attributes of the request too
            attributesExtractor { onStart { attributes.put("url.full", UrlTrimmingSpanExporter.trim(request.url.toString())) } }
        }
    }
}
