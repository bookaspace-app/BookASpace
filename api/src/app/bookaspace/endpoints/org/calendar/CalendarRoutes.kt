package app.bookaspace.endpoints.org.calendar

import app.bookaspace.app.CoreServices
import app.bookaspace.http.postJson
import app.bookaspace.calendarsync.CalendarConnector
import app.bookaspace.http.Rules
import app.bookaspace.openapi.responds
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get

/**
 * The organisation's Google Calendar, `/t/{slug}/calendar`, for its admins: what it has and the account a calendar has to be shared with, asking to
 * copy bookings to a calendar (a code is written into it, and is not in the answer: it has to be read from the calendar), giving the code back to start
 * copying, and stopping (events already there are left).
 */
fun Route.calendarRoutes(core: CoreServices) {
    val connector = core.connector

    tenantRoutes(core) {
        adminOnly {
            get("/calendar") {
                val connection = core.repos.tenants.calendarConnection(call.tenantContext.tenant.id)
                call.respond(CalendarResponse.from(connection, connector.serviceAccountEmail()))
            }

            postJson<PostRequest>("/calendar", postRules) { request ->
                val context = call.tenantContext
                val connection = connector.start(context.tenant.id, context.member.id, request.calendarId)
                call.respond(CalendarResponse.from(connection, connector.serviceAccountEmail()))
            }.responds<CalendarResponse>()

            postJson<ConfirmRequest>("/calendar/confirm", confirmRules) { request ->
                val context = call.tenantContext
                val connection = connector.confirm(context.tenant.id, context.member.id, request.code)
                call.respond(CalendarResponse.from(connection, connector.serviceAccountEmail()))
            }.responds<CalendarResponse>()

            delete("/calendar") {
                val context = call.tenantContext
                connector.disconnect(context.tenant.id, context.member.id)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private val postRules: Rules<PostRequest> = {
    check(CalendarConnector.isCalendarId(it.calendarId.trim()), "calendarId", "The calendar id is the address of the calendar, up to 256 characters, and not primary.")
}

private val confirmRules: Rules<ConfirmRequest> = { check(it.code.trim().length in 1..32, "code", "Type the code from the calendar.") }
