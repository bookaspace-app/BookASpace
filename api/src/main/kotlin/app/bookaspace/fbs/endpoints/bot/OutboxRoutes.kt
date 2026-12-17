package app.bookaspace.fbs.endpoints.bot

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The Outbox slice's routes: `POST /Bot` (Telegram's webhook), `/Me/Telegram`.
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/OutboxSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.outboxRoutes(core: CoreServices) {
}
