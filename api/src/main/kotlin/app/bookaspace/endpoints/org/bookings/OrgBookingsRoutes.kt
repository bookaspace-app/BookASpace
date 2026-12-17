package app.bookaspace.endpoints.org.bookings

import app.bookaspace.app.CoreServices
import app.bookaspace.bookings.BookingDetails
import app.bookaspace.bookings.BookingRules
import app.bookaspace.bookings.NewSlot
import app.bookaspace.data.TenantTimeZone
import app.bookaspace.endpoints.org.facilities.bookable.bookableFacilitiesRoute
import app.bookaspace.http.Invalid
import app.bookaspace.http.Refusal
import app.bookaspace.http.ValidationFailure
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.uuid
import app.bookaspace.tenancy.tenantContext
import app.bookaspace.tenancy.tenantRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * The bookings of an organisation, `/t/{slug}/Bookings`, made, changed and cancelled by its members, and the facilities they can pick from,
 * `/t/{slug}/Facilities/Bookable`.
 */
fun Route.orgBookingsRoutes(core: CoreServices) {
    val bookings = core.slices.orgBookings.tenantBookings

    tenantRoutes(core) {
        bookableFacilitiesRoute(core)

        // Every booking that is not cancelled, earliest first: with no `from` and no `to`, all of them, which is what the list shows. With a window, those that share any
        // time with it, which is what the timeline and picking a time ask for. A window is at most MAX_DAYS days.
        get("/Bookings") {
            val context = call.tenantContext
            val query = call.request.queryParameters
            val from = call.queryTime("from")
            val to = call.queryTime("to")
            val facilityId = call.queryId("facilityId")
            val bookedBy = if (query["mine"].toBoolean()) context.member.id else call.queryId("bookedBy")

            if (from == null && to == null) {
                call.respond(core.bookingResponses(context, bookings.listAll(context.tenant.id, facilityId, bookedBy)))
                return@get
            }

            val start = from ?: to!!.minusDays(DEFAULT_DAYS.toLong())
            val end = to ?: start.plusDays(DEFAULT_DAYS.toLong())
            if (!end.toInstant().isAfter(start.toInstant())) throw Refusal(400, "window-invalid", "The end of the window has to be after its start.", field = "to")
            if (Duration.between(start.toInstant(), end.toInstant()) > Duration.ofDays(MAX_DAYS.toLong())) {
                throw Refusal(400, "window-too-large", "A window can be up to $MAX_DAYS days.", field = "to")
            }

            val rows = bookings.list(context.tenant.id, start.toInstant(), end.toInstant(), facilityId, bookedBy, MAX_BOOKINGS + 1)
            if (rows.size > MAX_BOOKINGS) {
                throw Refusal(400, "window-too-large", "There are too many bookings in that window to show at once, so ask for a shorter one.", field = "to")
            }

            call.respond(core.bookingResponses(context, rows))
        }

        // Books one or several slots as the caller
        postJson<BookingPostRequest>("/Bookings", bookingPostValidator) { request ->
            val context = call.tenantContext
            val tenant = context.tenant
            val member = context.member
            val zone = TenantTimeZone.of(tenant)
            val now = core.clock.instant()
            val facilities = core.repos.facilities.ofTenant(tenant.id).associateBy { it.id }

            val failures = mutableListOf<ValidationFailure>()
            for ((i, slot) in request.slots.withIndex()) {
                fun fail(message: String, code: String) = failures.add(ValidationFailure("slots[$i]", message, code))

                val facility = facilities[slot.facilityId]
                if (facility == null) {
                    fail("There is no such facility.", "facility-unknown")
                } else if (!BookingRules.canBook(member, facility)) {
                    fail("You do not have permission to book ${facility.name}.", "facility-forbidden")
                }

                if (slot.startDateTime.toInstant().isBefore(now)) fail("The start has to be in the future.", "start-past")
                if (!slot.endDateTime.toInstant().isAfter(slot.startDateTime.toInstant())) fail("The end has to be after the start.", "end-before-start")
                if (!BookingRules.isOnSlot(slot.startDateTime, zone, tenant.slotMinutes) || !BookingRules.isOnSlot(slot.endDateTime, zone, tenant.slotMinutes)) {
                    fail("Times have to be on the ${tenant.slotMinutes} minutes.", "not-on-slot")
                }
            }
            if (failures.isNotEmpty()) throw Invalid(failures)

            core.quotas.checkBookings(tenant.id, request.slots.size)?.let { throw Refusal(403, it.code, it.reason) }

            val details = BookingDetails(request.title!!.trim(), clean(request.description), clean(request.contactName), clean(request.contactPhone))
            val slots = request.slots.map { NewSlot(it.facilityId, it.startDateTime.toInstant(), it.endDateTime.toInstant()) }
            val result = bookings.create(tenant.id, member, details, slots)
            if (!result.succeeded) {
                throw Invalid(
                    result.conflicts.map { conflict ->
                        val reason = conflict.withBookingId?.let { "Overlaps with booking $it." } ?: "Overlaps with slot ${conflict.withEarlierIndex!! + 1} in this request."
                        ValidationFailure("slots[${conflict.index}]", reason, "clash")
                    },
                    409,
                )
            }

            call.respond(HttpStatusCode.Created, core.bookingResponses(context, result.created))
        }

        get("/Bookings/{id}") {
            val context = call.tenantContext
            val row = bookings.find(context.tenant.id, call.uuid("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(core.bookingResponses(context, listOf(row)).single())
        }

        // Changes what a booking says, and when it is. Whoever made it never changes, and it stays at the facility it was made for. Its own booker, anyone in their
        // team and admins can change it.
        putJson<BookingPutRequest>("/Bookings/{id}", bookingPutValidator) { request ->
            val context = call.tenantContext
            val tenant = context.tenant
            val row = bookings.find(tenant.id, call.uuid("id")) ?: return@putJson call.respond(HttpStatusCode.NotFound)

            val bookedBy = core.repos.members.find(tenant.id, row.bookedByMemberId)
            if (!BookingRules.canManage(context.member, bookedBy)) throw Refusal(403, "not-yours", "You can only change bookings made by you or your team.")

            val start = request.startDateTime?.toInstant()
            val end = request.endDateTime?.toInstant()
            if ((start ?: row.startsAt) != row.startsAt || (end ?: row.endsAt) != row.endsAt) {
                val failures = timeChangeFailures(row.startsAt, row.endsAt, start!!, end!!, core.clock.instant(), TenantTimeZone.of(tenant), tenant.slotMinutes)
                if (failures.isNotEmpty()) throw Invalid(failures)
            }

            val details = BookingDetails(request.title!!.trim(), clean(request.description), clean(request.contactName), clean(request.contactPhone))
            val result = bookings.update(tenant.id, context.member, row.id, details, start, end)
            if (result.notFound) return@putJson call.respond(HttpStatusCode.NotFound)

            val saved = result.updated ?: throw Refusal(409, "clash", "Overlaps with booking ${result.clashesWith}.", field = "endDateTime")
            call.respond(core.bookingResponses(context, listOf(saved)).single())
        }

        // Cancels a booking, which is kept. Its own booker, anyone in their team and admins can.
        delete("/Bookings/{id}") {
            val context = call.tenantContext
            val tenant = context.tenant
            val row = bookings.find(tenant.id, call.uuid("id")) ?: return@delete call.respond(HttpStatusCode.NotFound)

            val bookedBy = core.repos.members.find(tenant.id, row.bookedByMemberId)
            if (!BookingRules.canManage(context.member, bookedBy)) throw Refusal(403, "not-yours", "You can only cancel bookings made by you or your team.")

            // Somebody else cancelled it in the meantime
            if (!bookings.cancel(tenant.id, context.member, row.id)) return@delete call.respond(HttpStatusCode.NotFound)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun clean(value: String?): String? = if (value.isNullOrBlank()) null else value.trim()

/**
 * Bookings that are over can't be moved. One that hasn't started can move anywhere in the future; one that is underway keeps its start and can only have its
 * end changed.
 */
private fun timeChangeFailures(previousStart: Instant, previousEnd: Instant, start: Instant, end: Instant, now: Instant, zone: ZoneId, slotMinutes: Int): List<ValidationFailure> {
    if (!previousEnd.isAfter(now)) return listOf(ValidationFailure("startDateTime", "This booking is over, so its time can no longer be changed.", "over"))

    val failures = mutableListOf<ValidationFailure>()
    if (!end.isAfter(start)) failures += ValidationFailure("endDateTime", "The end has to be after the start.", "end-before-start")

    if (start != previousStart) {
        if (!previousStart.isAfter(now)) {
            failures += ValidationFailure("startDateTime", "This booking has started, so only its end can be changed.", "started")
        } else if (start.isBefore(now)) {
            failures += ValidationFailure("startDateTime", "The start has to be in the future.", "start-past")
        }
    }

    if (!end.isAfter(now)) failures += ValidationFailure("endDateTime", "The end has to be in the future.", "end-past")

    if (!BookingRules.isOnSlot(start.atOffset(ZoneOffset.UTC), zone, slotMinutes) || !BookingRules.isOnSlot(end.atOffset(ZoneOffset.UTC), zone, slotMinutes)) {
        failures += ValidationFailure("startDateTime", "Times have to be on the $slotMinutes minutes.", "not-on-slot")
    }

    return failures
}

private fun ApplicationCall.queryTime(name: String): OffsetDateTime? =
    request.queryParameters[name]?.let {
        try {
            OffsetDateTime.parse(it)
        } catch (_: DateTimeParseException) {
            throw Invalid(listOf(ValidationFailure(name, "'$name' is not a valid date and time.")))
        }
    }

private fun ApplicationCall.queryId(name: String): UUID? =
    request.queryParameters[name]?.let {
        runCatching { UUID.fromString(it) }.getOrNull() ?: throw Invalid(listOf(ValidationFailure(name, "'$name' is not a valid ID.")))
    }
