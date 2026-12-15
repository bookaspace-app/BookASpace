package app.bookaspace.fbs.app

import app.bookaspace.fbs.auth.AuthScheme
import app.bookaspace.fbs.telemetry.FbsMetrics
import io.ktor.client.engine.HttpClientEngine
import java.time.Clock

/**
 * What tests put in the application's place, as `WithWebHostBuilder` and `ConfigureTestServices` did: another engine for each outgoing
 * HTTP client (a fake Telegram, a fake Google, Clerk's keys served from memory), another authentication scheme, the metrics to look at, and the time.
 * An engine that is given gets a client with no retries and no timeouts of its own.
 *
 * @property extraAuthentication A scheme that becomes the default one, in place of the cookie (the `X-Test-Phone` header of the harness).
 */
class AppOverrides(
    val telegramEngine: HttpClientEngine? = null,
    val googleEngine: HttpClientEngine? = null,
    val clerkEngine: HttpClientEngine? = null,
    val extraAuthentication: AuthScheme? = null,
    val metrics: FbsMetrics? = null,
    val clock: Clock? = null,
)
