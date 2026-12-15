package app.bookaspace.fbs.slices

import app.bookaspace.fbs.http.Middleware
import app.bookaspace.fbs.http.RateLimiter
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler
import io.ktor.server.application.Application
import kotlinx.coroutines.CoroutineScope

/** Work that runs for as long as the application does (a C# `BackgroundService` / hosted service). It is cancelled when the application stops. */
class BackgroundJob(val name: String, val run: suspend CoroutineScope.() -> Unit)

/** Something that has to be true before the application takes requests. Throwing stops it from starting. */
fun interface StartupCheck {
    suspend fun check()
}

/**
 * One part of the API, which a slice agent ports into one file of its own (`slices/<Name>Slice.kt`) and fills in. The application asks every slice for
 * what it provides, in the order of [Slices.all], and everything is already wired: a slice never edits another's file, or [Slices].
 *
 * A slice gets [app.bookaspace.fbs.app.CoreServices] when it is made, and makes its own services from it (a property, `by lazy` if it is needed
 * more than once and costs something). Its endpoints, handlers and jobs live in files of their own, under the packages of the C#
 * namespaces (`endpoints.org.units`), and only come together here.
 */
abstract class Slice {
    /** Registers the endpoints. See [Routes] for the groups (anonymous, cookie, clerk, tenant). */
    open fun routes(r: Routes) {}

    /** The outbox handlers, one for each message type the slice handles. */
    open fun outboxHandlers(): List<OutboxHandler> = emptyList()

    /** Hosted services: they are started with the application and cancelled when it stops. */
    open fun backgroundJobs(): List<BackgroundJob> = emptyList()

    /** What has to hold at startup (after the database schema was checked, before anything is served). */
    open fun startupChecks(): List<StartupCheck> = emptyList()

    /** Platform: Ktor plugins (compression, CORS, forwarded headers), installed before the router. */
    open fun installPlugins(app: Application) {}

    /** Platform: middleware, in the order the slices give them, outside the router (the read-only mode, the trace id header). */
    open fun middleware(): List<Middleware> = emptyList()

    /** Platform: the rate limiter that endpoints' policies are enforced with. The first slice to give one is used. */
    open fun rateLimiter(): RateLimiter? = null

    /** Frees what the slice holds, when the application stops (its jobs are cancelled already). */
    open fun close() {}
}
