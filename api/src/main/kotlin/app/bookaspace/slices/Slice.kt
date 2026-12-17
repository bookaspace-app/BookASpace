package app.bookaspace.slices

import app.bookaspace.outbox.OutboxHandler
import kotlinx.coroutines.CoroutineScope

/** Work that runs for as long as the application does. It is cancelled when the application stops. */
class BackgroundJob(val name: String, val run: suspend CoroutineScope.() -> Unit)

/** Something that has to be true before the application takes requests. Throwing stops it from starting. */
fun interface StartupCheck {
    suspend fun check()
}

/**
 * One part of the API, in one file of its own (`slices/<Name>Slice.kt`). The application asks every slice for
 * what it provides, in the order of [Slices.all]: its outbox handlers, background jobs and startup checks. Routes are Ktor ones, in `fun Route.xRoutes(core)` of the
 * feature's file (see `app/Module.kt`).
 *
 * A slice gets [app.bookaspace.app.CoreServices] when it is made, and makes its own services from it (a property, `by lazy` if it is needed
 * more than once and costs something). Its endpoints, handlers and jobs live in files of their own, under the packages named after the route
 * (`endpoints.org.teams`), and only come together here.
 */
abstract class Slice {
    /** The outbox handlers, one for each message type the slice handles. */
    open fun outboxHandlers(): List<OutboxHandler> = emptyList()

    /** Hosted services: they are started with the application and cancelled when it stops. */
    open fun backgroundJobs(): List<BackgroundJob> = emptyList()

    /** What has to hold at startup (after the database schema was checked, before anything is served). */
    open fun startupChecks(): List<StartupCheck> = emptyList()

    /** Frees what the slice holds, when the application stops (its jobs are cancelled already). */
    open fun close() {}
}
