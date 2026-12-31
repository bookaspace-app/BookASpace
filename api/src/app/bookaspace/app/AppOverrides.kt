package app.bookaspace.app

import app.bookaspace.telemetry.BookASpaceMetrics
import io.ktor.client.engine.HttpClientEngine
import io.ktor.server.auth.AuthenticationConfig
import java.time.Clock

/**
 * What tests put in the application's place: another engine for each outgoing
 * HTTP client (a fake Telegram, a fake Google), another authentication scheme, the metrics to look at, and the time.
 * An engine that is given gets a client with no retries and no timeouts of its own.
 *
 * @property sessionAuthentication Registers the provider named `session` (`authenticate("session")`) in place of the cookie's: the `X-Test-Phone` header of the harness.
 * @property telemetryProperties Settings for the OpenTelemetry SDK, by their `otel.*` names, for a test that looks at what is exported. The environment's come before them.
 */
class AppOverrides(
    val telegramEngine: HttpClientEngine? = null,
    val googleEngine: HttpClientEngine? = null,
    val sessionAuthentication: (AuthenticationConfig.() -> Unit)? = null,
    val metrics: BookASpaceMetrics? = null,
    val clock: Clock? = null,
    val telemetryProperties: Map<String, String> = emptyMap(),
)
