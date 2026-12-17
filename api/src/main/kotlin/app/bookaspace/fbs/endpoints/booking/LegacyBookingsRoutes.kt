package app.bookaspace.fbs.endpoints.booking

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The LegacyBookings slice's routes: `/Booking` and `/Admin/Bookings` (the phone number sign-in's bookings).
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/LegacyBookingsSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.legacyBookingsRoutes(core: CoreServices) {
}
