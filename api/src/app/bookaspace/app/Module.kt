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
import app.bookaspace.http.installPlatformPlugins
import app.bookaspace.mcp.mcpRoutes
import app.bookaspace.openapi.apiReferenceRoutes
import app.bookaspace.ratelimiting.installRateLimits
import io.ktor.server.application.Application
import io.ktor.server.routing.routing

/**
 * The application, as Ktor has it: the plugins that are around everything ([installPlatformPlugins]), authentication, the rate limits, and the routes. Every
 * feature is one `fun Route.xRoutes(core)` in a file of its own, and this is the one place that calls them. */
fun Application.module(core: CoreServices) {
    installPlatformPlugins(core)
    installAuthentication(core)
    installRateLimits(core)

    routing {
        healthRoutes(core.db)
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
    }

    // What AI assistants connect to, which the MCP library adds to the application and not to a route
    mcpRoutes(core)
}
