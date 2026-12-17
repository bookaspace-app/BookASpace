package app.bookaspace.testing

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import java.time.Clock
import app.bookaspace.auth.AuthScheme
import app.bookaspace.auth.SESSION_COOKIE

/**
 * The API with the real cookie scheme as its default one, instead of the `X-Test-Phone` header the other factories sign in with, for tests of the
 * cookie itself: signing in by Telegram code, and what is sent to a request that isn't signed in.
 */
class CookieApiFactory(clock: Clock? = null) : DatabaseApiFactory(clock = clock) {
    override val authentication: AuthScheme? get() = null

    /** A client that does not keep cookies: a test passes the one it was given with [cookieOf]. */
    fun createPlainClient(): HttpClient {
        val baseUrl = app.baseUrl
        val client = HttpClient(CIO) {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) { requestTimeoutMillis = 60_000 }
            defaultRequest { url(baseUrl) }
        }
        register(client)
        return client
    }

    companion object {
        /** The `name=value` of the auth cookie that a response sets, to send back in `Cookie`. */
        fun cookieOf(response: HttpResponse): String =
            response.headers.getAll(HttpHeaders.SetCookie).orEmpty().first { it.startsWith("${SESSION_COOKIE}=") }.substringBefore(';')
    }
}
