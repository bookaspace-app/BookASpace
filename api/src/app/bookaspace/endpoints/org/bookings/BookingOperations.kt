package app.bookaspace.endpoints.org.bookings

import app.bookaspace.app.CoreServices
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingDetails
import app.bookaspace.bookings.BookingRules
import app.bookaspace.bookings.NewSlot
import app.bookaspace.data.TenantTimeZone
import app.bookaspace.endpoints.BookingPostRequest
import app.bookaspace.endpoints.BookingPutRequest
import app.bookaspace.http.Invalid
import app.bookaspace.http.ProblemError
import app.bookaspace.http.Refusal
import app.bookaspace.tenancy.TenantContext
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/*
 * What members do with the bookings of their organisation, with every rule about who can and when. The routes (`/t/{slug}/bookings`) and the tools of AI
 * assistants (`/mcp`) both go through these, so neither can do what the other can't. What is refused is thrown, as a Refusal or an Invalid.
 */

private const val DEFAULT_DAYS = 31
private const val MAX_DAYS = 93

/** The window of time asked for: if only one end is given the other is [DEFAULT_DAYS] days away, and it is at most [MAX_DAYS] days. One of them has to be given. */
internal fun bookingWindow(from: OffsetDateTime?, to: OffsetDateTime?): Pair<Instant, Instant> {
    val start = from ?: to!!.minusDays(DEFAULT_DAYS.toLong())
    val end = to ?: start.plusDays(DEFAULT_DAYS.toLong())
    if (!end.toInstant().isAfter(start.toInstant())) throw Refusal(400, "window-invalid", "The end of the window has to be after its start.", field = "to")
    if (Duration.between(start.toInstant(), end.toInstant()) > Duration.ofDays(MAX_DAYS.toLong())) {
        throw Refusal(400, "window-too-large", "A window can be up to $MAX_DAYS days.", field = "to")
    }

    return start.toInstant() to end.toInstant()
}

/** Books one or several slots as the caller: all of them, or none if any can't be. [request] has been checked with [bookingPostRules]. */
suspend fun CoreServices.makeBookings(context: TenantContext, request: BookingPostRequest<Slot>): List<BookingResponse> {
    val tenant = context.tenant
    val member = context.member
    val zone = TenantTimeZone.of(tenant)
    val now = clock.instant()
    val facilities = repos.facilities.ofTenant(tenant.id).associateBy { it.id }

    val failures = mutableListOf<ProblemError>()
    for ((i, slot) in request.slots.withIndex()) {
        fun fail(message: String, code: String) = failures.add(ProblemError("slots[$i]", message, code))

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

    quotas.checkBookings(tenant.id, request.slots.size)?.let { throw Refusal(403, it.code, it.reason) }

    val details = BookingDetails(request.title!!.trim(), clean(request.description), clean(request.contactName), clean(request.contactPhone))
    val slots = request.slots.map { NewSlot(it.facilityId, it.startDateTime.toInstant(), it.endDateTime.toInstant()) }
    val result = tenantBookings.create(tenant.id, member, details, slots)
    if (!result.succeeded) {
        throw Invalid(
            result.conflicts.map { conflict ->
                val reason = conflict.withBookingId?.let { "Overlaps with booking $it." } ?: "Overlaps with slot ${conflict.withEarlierIndex!! + 1} in this request."
                ProblemError("slots[${conflict.index}]", reason, "clash")
            },
            409,
        )
    }

    return bookingResponses(context, result.created)
}

/**
 * Changes what a booking says, and when it is. Whoever made it never changes, and it stays at the facility it was made for. Its own booker, anyone in their
 * team and admins can change it. [request] has been checked with [bookingPutRules]. Null if there is no such booking.
 */
suspend fun CoreServices.changeBooking(context: TenantContext, id: UUID, request: BookingPutRequest): BookingResponse? {
    val tenant = context.tenant
    val row = manageableBooking(context, id, "change") ?: return null

    val start = request.startDateTime?.toInstant()
    val end = request.endDateTime?.toInstant()
    if (BookingRules.timeChanged(row, start, end)) {
        val failures = timeChangeFailures(row.startsAt, row.endsAt, start!!, end!!, clock.instant(), TenantTimeZone.of(tenant), tenant.slotMinutes)
        if (failures.isNotEmpty()) throw Invalid(failures)
    }

    val details = BookingDetails(request.title!!.trim(), clean(request.description), clean(request.contactName), clean(request.contactPhone))
    val result = tenantBookings.update(tenant.id, context.member, row.id, details, start, end)
    if (result.notFound) return null

    val saved = result.updated ?: throw Refusal(409, "clash", "Overlaps with booking ${result.clashesWith}.", field = "endDateTime")
    return bookingResponses(context, listOf(saved)).single()
}

/** Cancels a booking, which is kept. Its own booker, anyone in their team and admins can. False if there is no such booking, or somebody else cancelled it in the meantime. */
suspend fun CoreServices.cancelBooking(context: TenantContext, id: UUID): Boolean {
    val row = manageableBooking(context, id, "cancel") ?: return false
    return tenantBookings.cancel(context.tenant.id, context.member, row.id)
}

/** The booking, if the caller can [change] it, which is a refusal if they can't. Null if there is no such booking. */
private suspend fun CoreServices.manageableBooking(context: TenantContext, id: UUID, change: String): Booking? {
    val booking = tenantBookings.find(context.tenant.id, id) ?: return null
    val bookedBy = repos.members.find(context.tenant.id, booking.bookedByMemberId)
    if (!BookingRules.canManage(context.member, bookedBy)) throw Refusal(403, "not-yours", "You can only $change bookings made by you or your team.")
    return booking
}

private fun clean(value: String?): String? = if (value.isNullOrBlank()) null else value.trim()

/**
 * Bookings that are over can't be moved. One that hasn't started can move anywhere in the future; one that is underway keeps its start and can only have its
 * end changed.
 */
private fun timeChangeFailures(previousStart: Instant, previousEnd: Instant, start: Instant, end: Instant, now: Instant, zone: ZoneId, slotMinutes: Int): List<ProblemError> {
    if (!previousEnd.isAfter(now)) return listOf(ProblemError("startDateTime", "This booking is over, so its time can no longer be changed.", "over"))

    val failures = mutableListOf<ProblemError>()
    if (!end.isAfter(start)) failures += ProblemError("endDateTime", "The end has to be after the start.", "end-before-start")

    if (start != previousStart) {
        if (!previousStart.isAfter(now)) {
            failures += ProblemError("startDateTime", "This booking has started, so only its end can be changed.", "started")
        } else if (start.isBefore(now)) {
            failures += ProblemError("startDateTime", "The start has to be in the future.", "start-past")
        }
    }

    if (!end.isAfter(now)) failures += ProblemError("endDateTime", "The end has to be in the future.", "end-past")

    if (!BookingRules.isOnSlot(start.atOffset(ZoneOffset.UTC), zone, slotMinutes) || !BookingRules.isOnSlot(end.atOffset(ZoneOffset.UTC), zone, slotMinutes)) {
        failures += ProblemError("startDateTime", "Times have to be on the $slotMinutes minutes.", "not-on-slot")
    }

    return failures
}
