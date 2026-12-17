package app.bookaspace.app

import app.bookaspace.telemetry.BookASpaceMetrics
import io.ktor.client.engine.HttpClientEngine
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import java.time.Clock

/**
 * What tests put in the application's place, as `WithWebHostBuilder` and `ConfigureTestServices` did: another engine for each outgoing
 * HTTP client (a fake Telegram, a fake Google, Clerk's keys served from memory), another authentication scheme, the metrics to look at, and the time.
 * An engine that is given gets a client with no retries and no timeouts of its own.
 *
 * @property sessionAuthentication Registers the provider named `session` (`authenticate("session")`) in place of the cookie's: the `X-Test-Phone` header of the harness.
 * @property remoteAddress Stands in for the connection a request came over, which a test client can't choose (the C# tests' `RemoteAddressFilter`): the address
 *   it returns for a call is taken as the connection's, before forwarded headers are looked at. Null is the real connection.
 */
class AppOverrides(
    val telegramEngine: HttpClientEngine? = null,
    val googleEngine: HttpClientEngine? = null,
    val clerkEngine: HttpClientEngine? = null,
    val sessionAuthentication: (AuthenticationConfig.() -> Unit)? = null,
    val metrics: BookASpaceMetrics? = null,
    val clock: Clock? = null,
    val remoteAddress: ((ApplicationCall) -> String?)? = null,
)
