package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The Platform slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `RateLimiting/`, `Middleware/` (`ReadOnlyMiddleware`, `TraceIdMiddleware`), `Health/`, `Telemetry/DatabaseGauges.cs`, forwarded headers, CORS, response compression, OpenAPI and Scalar, OTLP export, and `StartupTests`, `HealthTests`, `RateLimitTests`, `MetricsTests`.
 *
 * The hooks are all here: [installPlugins] (Ktor plugins that go before the router: `install(CORS)`, `install(Compression)`, `install(XForwardedHeaders)`), [middleware] (around the router),
 * [rateLimiter] (called for every endpoint that names a policy; `RateLimitPolicies` has the names), [routes] (health at `/health` and `/alive`, `/openapi/v1.json` from `src/main/resources/openapi/`, Scalar) and
 * [backgroundJobs] (the database gauges: register them on `core.metrics.meter`). OTLP export is `app/OpenTelemetrySetup.kt`, which only this slice edits.
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class PlatformSlice(val core: CoreServices) : Slice() {
    override fun installPlugins(app: io.ktor.server.application.Application) {
        // TODO(Platform): forwarded headers, response compression (brotli is not in Ktor: gzip and deflate), CORS (see Program.cs)
    }

    override fun middleware(): List<app.bookaspace.fbs.http.Middleware> = emptyList() // TODO(Platform): TraceIdMiddleware, ReadOnlyMiddleware

    override fun rateLimiter(): app.bookaspace.fbs.http.RateLimiter? = null // TODO(Platform): the rate limiter, keyed as RateLimiting.cs does

    // Note on tests: `FbsApiFactory(...)` without a database fails on its first client with a message naming `ConnectionStrings:db` (the StartupTests).
    override fun routes(r: Routes) {
        // TODO(Platform): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(Platform): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(Platform): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(Platform): what has to hold before requests are served
}
