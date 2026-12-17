package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The Tenants slice's routes: `/Tenants/{slug}/Deletion`, and `/t/{slug}` with its Me, Settings, Facilities, Audit and Export: `tenantRoutes(core) { ... }`.
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/TenantsSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.tenantsRoutes(core: CoreServices) {
}
