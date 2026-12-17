package app.bookaspace.endpoints.org.calendar

import app.bookaspace.app.CoreServices
import app.bookaspace.http.postJson
import app.bookaspace.calendarsync.CalendarConnector
import app.bookaspace.http.validator
import app.bookaspace.tenancy.adminOnly
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get

/**
 * The organisation's Google Calendar, `/t/{slug}/Calendar`, for its admins: what it has and the account a calendar has to be shared with, asking to
 * copy bookings to a calendar (a code is written into it, and is not in the answer: it has to be read from the calendar), giving the code back to start
 * copying, and stopping (events already there are left).
 */
fun Route.calendarRoutes(core: CoreServices) {
    val connector = core.slices.calendar.connector

    tenantRoutes(core) {
        adminOnly {
            get("/Calendar") {
                val connection = core.repos.tenants.calendarConnection(call.tenantContext.tenant.id)
                call.respond(CalendarResponse.from(connection, connector.serviceAccountEmail()))
            }

            postJson<PostRequest>("/Calendar", postValidator) { request ->
                val context = call.tenantContext
                val connection = connector.start(context.tenant.id, context.member.id, request.calendarId)
                call.respond(CalendarResponse.from(connection, connector.serviceAccountEmail()))
            }

            postJson<ConfirmRequest>("/Calendar/Confirm", confirmValidator) { request ->
                val context = call.tenantContext
                val connection = connector.confirm(context.tenant.id, context.member.id, request.code)
                call.respond(CalendarResponse.from(connection, connector.serviceAccountEmail()))
            }

            delete("/Calendar") {
                val context = call.tenantContext
                connector.disconnect(context.tenant.id, context.member.id)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

private val postValidator =
    validator<PostRequest> {
        ruleFor(PostRequest::calendarId) {
            must { CalendarConnector.isCalendarId(it.trim()) }.withMessage("The calendar id is the address of the calendar, up to 256 characters, and not primary.")
        }
    }

private val confirmValidator =
    validator<ConfirmRequest> {
        ruleFor(ConfirmRequest::code) { must { it.trim().length in 1..32 }.withMessage("Type the code from the calendar.") }
    }
