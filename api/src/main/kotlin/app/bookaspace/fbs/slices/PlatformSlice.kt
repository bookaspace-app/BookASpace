package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.app.OpenTelemetrySetup
import app.bookaspace.fbs.health.DatabaseHealthCheck
import app.bookaspace.fbs.health.HealthEndpoints
import app.bookaspace.fbs.http.Middleware
import app.bookaspace.fbs.http.RateLimiter
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.middleware.CorsMiddleware
import app.bookaspace.fbs.middleware.ReadOnlyMiddleware
import app.bookaspace.fbs.middleware.RequestTelemetryMiddleware
import app.bookaspace.fbs.middleware.TraceIdMiddleware
import app.bookaspace.fbs.middleware.installResponseCompression
import app.bookaspace.fbs.openapi.ApiReference
import app.bookaspace.fbs.ratelimiting.FbsRateLimiter
import app.bookaspace.fbs.ratelimiting.TrustedForwardedHeaders
import app.bookaspace.fbs.telemetry.DatabaseGauges
import io.ktor.server.application.Application

/**
 * The Platform slice: what is around the endpoints (`Program.cs`, `Fbs.ServiceDefaults`), in the order the C# app had it:
 *
 * 1. Forwarded headers: the client's address and scheme behind a proxy, believed only from a proxy in a private range ([TrustedForwardedHeaders]). First, so that
 *    what comes after sees the client's address.
 * 2. The request's telemetry (a span and `http.server.request.duration`, when the metrics are OpenTelemetry's).
 * 3. The trace id header on every response ([TraceIdMiddleware]).
 * 4. The read-only mode of a move ([ReadOnlyMiddleware]).
 * 5. Response compression for JSON, Brotli and gzip (a plugin: [installResponseCompression]).
 * 6. CORS ([CorsMiddleware]).
 * 7. Authentication, authorization (the router's) and then the rate limiter ([FbsRateLimiter]), after both: some limits follow the person authorization identified,
 *    and some follow the address.
 *
 * Its endpoints are `/health` (and `/alive` in Development), the OpenAPI document at `/openapi/v1.json` and the API reference page at `/scalar`. It also keeps the database
 * gauges up to date ([DatabaseGauges]).
 */
class PlatformSlice(val core: CoreServices) : Slice() {
    /** The gauges of what is waiting to be sent and how many there are of what, which are registered on the application's meter. */
    val databaseGauges: DatabaseGauges by lazy { DatabaseGauges(core.metrics.meter, core.clock) }

    private val health by lazy { DatabaseHealthCheck(core.db) }

    private val rateLimiter by lazy { FbsRateLimiter(core.config, core.metrics) }

    override fun installPlugins(app: Application) {
        app.installResponseCompression()
    }

    override fun middleware(): List<Middleware> =
        listOfNotNull(
            TrustedForwardedHeaders.from(core.config, core.overrides.remoteAddress),
            OpenTelemetrySetup.openTelemetryOf(core.metrics)?.let { RequestTelemetryMiddleware(it) },
            TraceIdMiddleware(),
            ReadOnlyMiddleware(core.config),
            CorsMiddleware.from(core.config),
        )

    override fun rateLimiter(): RateLimiter = rateLimiter

    override fun routes(r: Routes) {
        HealthEndpoints(health, core.config.isDevelopment).register(r)
        ApiReference().register(r)
    }

    override fun backgroundJobs(): List<BackgroundJob> =
        listOf(BackgroundJob("database-gauges") { DatabaseGauges.keepUpToDate(databaseGauges, core.db, core.config) })

    override fun close() {
        // Only what was made has anything to free
        health.close()
        databaseGauges.close()
    }
}
