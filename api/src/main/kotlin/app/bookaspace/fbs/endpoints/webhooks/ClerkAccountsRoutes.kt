package app.bookaspace.fbs.endpoints.webhooks

import app.bookaspace.fbs.app.CoreServices
import io.ktor.server.routing.Route

/**
 * The ClerkAccounts slice's routes: `/Webhooks/Clerk` (anonymous, rate limited as `RateLimitPolicies.WEBHOOK`) and `/Me/Export` (`clerkRoutes`).
 *
 * Empty until the slice is converted. Until then its endpoints are served by the old router (`slices/ClerkAccountsSlice.kt`, `routes(r: Routes)`), which the Ktor
 * routes are mounted in front of: when an endpoint is written here with Ktor and Exposed, take it out of that slice's `routes`. See "New core: how to convert a slice".
 */
@Suppress("UNUSED_PARAMETER")
fun Route.clerkAccountsRoutes(core: CoreServices) {
}
