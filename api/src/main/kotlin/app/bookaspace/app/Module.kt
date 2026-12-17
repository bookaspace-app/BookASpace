package app.bookaspace.app

import app.bookaspace.auth.installAuthentication
import app.bookaspace.endpoints.auth.legacyAuthRoutes
import app.bookaspace.endpoints.booking.legacyBookingsRoutes
import app.bookaspace.endpoints.bot.outboxRoutes
import app.bookaspace.endpoints.me.get.meRoutes
import app.bookaspace.endpoints.org.bookings.orgBookingsRoutes
import app.bookaspace.endpoints.org.calendar.calendarRoutes
import app.bookaspace.endpoints.org.facilities.facilitiesRoutes
import app.bookaspace.endpoints.org.members.membersRoutes
import app.bookaspace.endpoints.org.teams.teamsRoutes
import app.bookaspace.endpoints.tenants.post.tenantsPostRoutes
import app.bookaspace.endpoints.tenants.tenantsRoutes
import app.bookaspace.endpoints.webhooks.clerkAccountsRoutes
import app.bookaspace.health.healthRoutes
import app.bookaspace.http.Router
import app.bookaspace.http.installPlatformPlugins
import app.bookaspace.openapi.apiReferenceRoutes
import app.bookaspace.ratelimiting.installRateLimits
import io.ktor.server.application.Application
import io.ktor.server.routing.Route
import io.ktor.server.routing.route
import io.ktor.server.routing.routing

/**
 * The application, as Ktor has it: the plugins that are around everything ([installPlatformPlugins]), authentication, the rate limits, and the routes. Every
 * feature is one `fun Route.xRoutes(core)` in a file of its own, and this is the one place that calls them.
 *
 * [legacy] is the old router (`http/Routing.kt`), mounted behind everything for the endpoints that have not been written as Ktor routes yet: a request that no route
 * here matches goes to it, and it answers 404 or 405 when it has nothing either. It goes when the last endpoint is converted.
 */
fun Application.module(core: CoreServices, legacy: Router) {
    installPlatformPlugins(core)
    installAuthentication(core)
    installRateLimits(core)

    routing {
        healthRoutes(core.slices.platform.health, core.config.isDevelopment)
        apiReferenceRoutes()

        // One for each feature: a function in the feature's file, which is where an endpoint of it is written
        teamsRoutes(core)
        tenantsPostRoutes(core)
        meRoutes(core)
        legacyAuthRoutes(core)
        legacyBookingsRoutes(core)
        outboxRoutes(core)
        calendarRoutes(core)
        clerkAccountsRoutes(core)
        tenantsRoutes(core)
        membersRoutes(core)
        facilitiesRoutes(core)
        orgBookingsRoutes(core)

        legacyRoutes(legacy)
    }
}

@Deprecated("The old router goes when the last endpoint is a Ktor route")
private fun Route.legacyRoutes(legacy: Router) {
    route("{...}") { handle { legacy.handle(call) } }
}
