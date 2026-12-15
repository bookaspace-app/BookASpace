package app.bookaspace.fbs.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout

/**
 * The HTTP clients the application talks to the world with. In the application they have what the standard resilience handler of the C# service
 * defaults gave every `HttpClient`: a timeout (30 seconds for a request) and retries (3, with exponential backoff, for a server error or an
 * exception). A test that gives an engine gets a client on it with none of that, so a failure is seen once.
 */
internal object HttpClients {
    fun create(engine: HttpClientEngine?): HttpClient =
        if (engine != null) {
            HttpClient(engine) { expectSuccess = false }
        } else {
            HttpClient(CIO) {
                expectSuccess = false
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
