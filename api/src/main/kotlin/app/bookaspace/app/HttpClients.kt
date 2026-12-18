package app.bookaspace.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

/**
 * The HTTP clients the application talks to the world with. In the application they have a timeout (30 seconds for a request) and retries (3, with exponential backoff, for a server error or an
 * exception). A test that gives an engine gets a client on it with none of that, so a failure is seen once.
 */
internal object HttpClients {
    /** What is sent to Telegram and Google and what comes back: names that are not in a class are ignored, and a null is left out. */
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun create(engine: HttpClientEngine?): HttpClient =
        if (engine != null) {
            HttpClient(engine) {
                expectSuccess = false
                install(ContentNegotiation) { json(json) }
            }
        } else {
            HttpClient(CIO) {
                expectSuccess = false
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
                }
            }
        }
}
