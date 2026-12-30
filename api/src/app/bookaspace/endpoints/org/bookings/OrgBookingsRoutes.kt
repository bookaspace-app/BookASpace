package app.bookaspace.endpoints.org.bookings

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.BookingPostRequest
import app.bookaspace.endpoints.BookingPutRequest
import app.bookaspace.http.Refusal
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.queryTime
import app.bookaspace.http.queryUuid
import app.bookaspace.http.uuid
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get

private const val MAX_BOOKINGS = 2000

/**
 * The bookings of an organisation, `/t/{slug}/bookings`, made, changed and cancelled by its members. What they can do is in `BookingOperations.kt`.
 */
fun Route.orgBookingsRoutes(core: CoreServices) {
    val bookings = core.tenantBookings

    tenantRoutes(core) {
        // Every booking that is not cancelled, earliest first: with no `from` and no `to`, all of them, which is what the list shows. With a window, those that share any
        // time with it, which is what the timeline and picking a time ask for.
        get("/bookings") {
            val context = call.tenantContext
            val query = call.request.queryParameters
            val from = call.queryTime("from")
            val to = call.queryTime("to")
            val facilityId = call.queryUuid("facilityId")
            val bookedBy = if (query["mine"].toBoolean()) context.member.id else call.queryUuid("bookedBy")

            if (from == null && to == null) {
                call.respond(core.bookingResponses(context, bookings.listAll(context.tenant.id, facilityId, bookedBy)))
                return@get
            }

            val (start, end) = bookingWindow(from, to)
            val rows = bookings.list(context.tenant.id, start, end, facilityId, bookedBy, MAX_BOOKINGS + 1)
            if (rows.size > MAX_BOOKINGS) {
                throw Refusal(400, "window-too-large", "There are too many bookings in that window to show at once, so ask for a shorter one.", field = "to")
            }

            call.respond(core.bookingResponses(context, rows))
        }

        postJson<BookingPostRequest<Slot>>("/bookings", bookingPostRules) { request ->
            call.respond(HttpStatusCode.Created, core.makeBookings(call.tenantContext, request))
        }

        get("/bookings/{id}") {
            val context = call.tenantContext
            val row = bookings.find(context.tenant.id, call.uuid("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(core.bookingResponses(context, listOf(row)).single())
        }

        putJson<BookingPutRequest>("/bookings/{id}", bookingPutRules) { request ->
            val changed = core.changeBooking(call.tenantContext, call.uuid("id"), request)
            if (changed == null) call.respond(HttpStatusCode.NotFound) else call.respond(changed)
        }

        delete("/bookings/{id}") {
            call.respond(if (core.cancelBooking(call.tenantContext, call.uuid("id"))) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
        }
    }
}
