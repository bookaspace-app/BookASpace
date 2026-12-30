package app.bookaspace.endpoints.org.bookings

import app.bookaspace.app.CoreServices
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingDetails
import app.bookaspace.bookings.BookingRules
import app.bookaspace.bookings.CONTACT_NAME_LENGTH
import app.bookaspace.bookings.CONTACT_PHONE_LENGTH
import app.bookaspace.bookings.DESCRIPTION_LENGTH
import app.bookaspace.bookings.MAX_SLOTS
import app.bookaspace.bookings.NewSlot
import app.bookaspace.bookings.TITLE_LENGTH
import app.bookaspace.data.TenantTimeZone
import app.bookaspace.endpoints.BookingPostRequest
import app.bookaspace.endpoints.BookingPutRequest
import app.bookaspace.facilities.Facility
import app.bookaspace.http.Invalid
import app.bookaspace.http.ProblemError
import app.bookaspace.http.Problems
import app.bookaspace.http.Refusal
import app.bookaspace.http.Rules
import app.bookaspace.http.require
import app.bookaspace.members.Member
import app.bookaspace.tenancy.TenantContext
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

private const val DEFAULT_DAYS = 31L
private const val MAX_DAYS = 93L

/** The bookings of an organisation, for the member of it who is asking. */
fun CoreServices.bookingsFor(context: TenantContext): MemberBookings = MemberBookings(this, context)

/** @property more Whether there were more than were asked for, which are not here. */
class BookingPage(val bookings: List<BookingResponse>, val more: Boolean)

/**
 * What a member can see and do with the bookings of their organisation. The routes (`/t/{slug}/bookings`) and the tools of AI assistants (`/mcp`) are both only
 * a way in to this, so neither can do what the other can't.
 *
 * Every rule is kept here, and there is nothing to check first: what is wrong with a request, or not allowed, is thrown as an `Invalid` or a `Refusal` that says
 * why, and then nothing has been changed. A booking that isn't there, is another organisation's or was cancelled is null (or false), and never a refusal.
 */
class MemberBookings internal constructor(private val core: CoreServices, private val context: TenantContext) {
    private val tenant = context.tenant
    private val member = context.member
    private val zone = TenantTimeZone.of(tenant)
    private val bookings = core.tenantBookings

    /** Every booking that was not cancelled, whenever it is, earliest first. */
    suspend fun all(facilityId: UUID? = null, bookedBy: UUID? = null): List<BookingResponse> = asSeen(bookings.listAll(tenant.id, facilityId, bookedBy))

    /**
     * The bookings that share any time with a window, earliest first, and at most [limit] of them. If only one end is given the other is 31 days
     * away, and if neither is, it starts now. It can be up to 93 days.
     */
    suspend fun inWindow(from: OffsetDateTime?, to: OffsetDateTime?, facilityId: UUID? = null, bookedBy: UUID? = null, limit: Int): BookingPage {
        val start = from?.toInstant() ?: to?.toInstant()?.minus(Duration.ofDays(DEFAULT_DAYS)) ?: core.clock.instant()
        val end = to?.toInstant() ?: start.plus(Duration.ofDays(DEFAULT_DAYS))
        if (!end.isAfter(start)) throw Refusal(400, "window-invalid", "The end of the window has to be after its start.", field = "to")
        if (Duration.between(start, end) > Duration.ofDays(MAX_DAYS)) throw Refusal(400, "window-too-large", "A window can be up to $MAX_DAYS days.", field = "to")

        val rows = bookings.list(tenant.id, start, end, facilityId, bookedBy, limit + 1)
        return BookingPage(asSeen(rows.take(limit)), more = rows.size > limit)
    }

    suspend fun find(id: UUID): BookingResponse? = bookings.find(tenant.id, id)?.let { asSeen(it) }

    /** Books one or several slots as the member: all of them, or none if any can't be. */
    suspend fun make(request: BookingPostRequest<Slot>): List<BookingResponse> {
        postRules.require(request)

        val facilities = core.repos.facilities.ofTenant(tenant.id)
        val failures = request.slots.flatMapIndexed { i, slot -> slotFailures("slots[$i]", slot, facilities.find { it.id == slot.facilityId }) }
        if (failures.isNotEmpty()) throw Invalid(failures)

        core.quotas.checkBookings(tenant.id, request.slots.size)?.let { throw Refusal(403, it.code, it.reason) }

        val details = detailsOf(request.title, request.description, request.contactName, request.contactPhone)
        val slots = request.slots.map { NewSlot(it.facilityId, it.startDateTime.toInstant(), it.endDateTime.toInstant()) }
        val result = bookings.create(tenant.id, member, details, slots)
        if (!result.succeeded) {
            throw Invalid(
                result.conflicts.map { conflict ->
                    val reason = conflict.withBookingId?.let { "Overlaps with booking $it." } ?: "Overlaps with slot ${conflict.withEarlierIndex!! + 1} in this request."
                    ProblemError("slots[${conflict.index}]", reason, "clash")
                },
                409,
            )
        }

        return asSeen(result.created, facilities)
    }

    /**
     * Changes what a booking says, and when it is, to what [edit] makes of it as it is now. Whoever made it never changes, and it stays at the facility it was made
     * for. Its own booker, anyone in their team and admins can change it.
     */
    suspend fun change(id: UUID, edit: (Booking) -> BookingPutRequest): BookingResponse? {
        val row = manageable(id, "change") ?: return null
        val request = edit(row)
        putRules.require(request)

        val start = request.startDateTime?.toInstant()
        val end = request.endDateTime?.toInstant()
        if (BookingRules.timeChanged(row, start, end)) {
            val failures = timeChangeFailures(row.startsAt, row.endsAt, start!!, end!!, core.clock.instant(), zone, tenant.slotMinutes)
            if (failures.isNotEmpty()) throw Invalid(failures)
        }

        val result = bookings.update(tenant.id, member, row.id, detailsOf(request.title, request.description, request.contactName, request.contactPhone), start, end)
        if (result.notFound) return null

        return asSeen(result.updated ?: throw Refusal(409, "clash", "Overlaps with booking ${result.clashesWith}.", field = "endDateTime"))
    }

    /** Cancels a booking, which is kept. Its own booker, anyone in their team and admins can. False if somebody else cancelled it in the meantime, too. */
    suspend fun cancel(id: UUID): Boolean {
        val row = manageable(id, "cancel") ?: return false
        return bookings.cancel(tenant.id, member, row.id)
    }

    /** The booking, if the member can [action] it, which is a refusal if they can't. */
    private suspend fun manageable(id: UUID, action: String): Booking? {
        val booking = bookings.find(tenant.id, id) ?: return null
        val bookedBy = core.repos.members.find(tenant.id, booking.bookedByMemberId)
        if (!BookingRules.canManage(member, bookedBy)) throw Refusal(403, "not-yours", "You can only $action bookings made by you or your team.")
        return booking
    }

    private fun slotFailures(field: String, slot: Slot, facility: Facility?): List<ProblemError> =
        buildList {
            fun fail(message: String, code: String) = add(ProblemError(field, message, code))

            if (facility == null) {
                fail("There is no such facility.", "facility-unknown")
            } else if (!BookingRules.canBook(member, facility)) {
                fail("You do not have permission to book ${facility.name}.", "facility-forbidden")
            }

            if (slot.startDateTime.toInstant().isBefore(core.clock.instant())) fail("The start has to be in the future.", "start-past")
            if (!slot.endDateTime.toInstant().isAfter(slot.startDateTime.toInstant())) fail("The end has to be after the start.", "end-before-start")
            if (!BookingRules.isOnSlot(slot.startDateTime, zone, tenant.slotMinutes) || !BookingRules.isOnSlot(slot.endDateTime, zone, tenant.slotMinutes)) {
                fail("Times have to be on the ${tenant.slotMinutes} minutes.", "not-on-slot")
            }
        }

    private suspend fun asSeen(row: Booking): BookingResponse = asSeen(listOf(row)).single()

    /** Bookings as the member sees them: with the facility and people named, and times in the organisation's zone. */
    private suspend fun asSeen(rows: List<Booking>, known: List<Facility>? = null): List<BookingResponse> {
        val facilities = (known ?: core.repos.facilities.ofTenant(tenant.id)).associateBy { it.id }
        // Including those who have left: what they booked is still theirs
        val members = core.repos.members.ofTenant(tenant.id).associateBy { it.id }

        fun personOf(member: Member?): Person? = member?.let { Person(it.id, it.displayName, it.teamId) }

        return rows.map { row ->
            val bookedBy = members[row.bookedByMemberId]
            BookingResponse(
                id = row.id,
                facilityId = row.facilityId,
                facilityName = facilities[row.facilityId]?.name,
                startDateTime = row.startsAt.atZone(zone).toOffsetDateTime(),
                endDateTime = row.endsAt.atZone(zone).toOffsetDateTime(),
                title = row.title,
                description = row.description,
                contactName = row.contactName,
                contactPhone = row.contactPhone,
                bookedBy = personOf(bookedBy) ?: Person(row.bookedByMemberId, "Unknown"),
                updatedBy = personOf(row.updatedByMemberId?.let { members[it] }),
                canManage = BookingRules.canManage(member, bookedBy),
            )
        }
    }
}

private val postRules: Rules<BookingPostRequest<Slot>> = {
    bookingTextRules(it.title, it.description, it.contactName, it.contactPhone)
    check(it.slots.isNotEmpty(), "slots", "Select at least one time slot")
    check(it.slots.size <= MAX_SLOTS, "slots", "At most $MAX_SLOTS can be booked together")
}

private val putRules: Rules<BookingPutRequest> = {
    bookingTextRules(it.title, it.description, it.contactName, it.contactPhone)
    check(it.startDateTime == null || it.endDateTime != null, "endDateTime", "The end is needed when changing the time.")
    check(it.endDateTime == null || it.startDateTime != null, "startDateTime", "The start is needed when changing the time.")
}

/** What the text of a booking has to be, which is the same for every endpoint that makes or changes one. */
private fun Problems.bookingTextRules(title: String?, description: String?, contactName: String?, contactPhone: String?) {
    notBlank("title", title)
    maxLength("title", title, TITLE_LENGTH)
    maxLength("description", description, DESCRIPTION_LENGTH)
    maxLength("contactName", contactName, CONTACT_NAME_LENGTH)
    maxLength("contactPhone", contactPhone, CONTACT_PHONE_LENGTH)
}

private fun detailsOf(title: String?, description: String?, contactName: String?, contactPhone: String?) =
    BookingDetails(title!!.trim(), clean(description), clean(contactName), clean(contactPhone))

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
