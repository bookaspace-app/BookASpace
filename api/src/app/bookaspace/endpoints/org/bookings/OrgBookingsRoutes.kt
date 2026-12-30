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
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get

private const val MAX_BOOKINGS = 2000

/** The bookings of an organisation, `/t/{slug}/bookings`: see [MemberBookings] for what its members can do. */
fun Route.orgBookingsRoutes(core: CoreServices) {
    fun RoutingContext.bookings() = core.bookingsFor(call.tenantContext)

    tenantRoutes(core) {
        // With no `from` and no `to`, all of them, which is what the list shows. With a window, those in it, which is what the timeline and picking a time ask for.
        get("/bookings") {
            val from = call.queryTime("from")
            val to = call.queryTime("to")
            val facilityId = call.queryUuid("facilityId")
            val bookedBy = if (call.request.queryParameters["mine"].toBoolean()) call.tenantContext.member.id else call.queryUuid("bookedBy")
            if (from == null && to == null) return@get call.respond(bookings().all(facilityId, bookedBy))

            val page = bookings().inWindow(from, to, facilityId, bookedBy, MAX_BOOKINGS)
            if (page.more) throw Refusal(400, "window-too-large", "There are too many bookings in that window to show at once, so ask for a shorter one.", field = "to")
            call.respond(page.bookings)
        }

        postJson<BookingPostRequest<Slot>>("/bookings") { call.respond(HttpStatusCode.Created, bookings().make(it)) }

        get("/bookings/{id}") { respondOrNotFound(bookings().find(call.uuid("id"))) }

        putJson<BookingPutRequest>("/bookings/{id}") { request -> respondOrNotFound(bookings().change(call.uuid("id")) { request }) }

        delete("/bookings/{id}") { call.respond(if (bookings().cancel(call.uuid("id"))) HttpStatusCode.NoContent else HttpStatusCode.NotFound) }
    }
}

private suspend fun RoutingContext.respondOrNotFound(booking: BookingResponse?) = if (booking == null) call.respond(HttpStatusCode.NotFound) else call.respond(booking)
