package app.bookaspace.fbs.endpoints.org.bookings

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The OrgBookings slice's routes: `/t/{slug}/Bookings` and `/t/{slug}/Facilities/Bookable`: `tenantRoutes(core) { ... }`.
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/OrgBookingsSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.orgBookingsRoutes(core: CoreServices) {
}
