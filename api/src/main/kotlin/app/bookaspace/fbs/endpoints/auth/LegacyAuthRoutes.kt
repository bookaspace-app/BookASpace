package app.bookaspace.fbs.endpoints.auth

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The LegacyAuth slice's routes: `/Auth`, `/Facility`, `/NominalRoll` and `/Admin/Users`, which are signed in with the phone number's cookie: `sessionRoutes`-style, `authenticate(AuthProviders.SESSION) { ... }`.
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/LegacyAuthSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.legacyAuthRoutes(core: CoreServices) {
}
