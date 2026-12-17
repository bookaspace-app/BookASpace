package app.bookaspace.fbs.endpoints.org.members

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The Members slice's routes: `/t/{slug}/Members`, `/t/{slug}/Invites`, `/Invites` and `/Claims`.
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/MembersSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.membersRoutes(core: CoreServices) {
}
