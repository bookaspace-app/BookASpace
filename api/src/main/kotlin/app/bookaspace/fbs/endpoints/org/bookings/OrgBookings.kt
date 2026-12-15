@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.fbs.endpoints.org.bookings

import app.bookaspace.fbs.bookings.BookingDetails
import app.bookaspace.fbs.bookings.BookingRules
import app.bookaspace.fbs.bookings.NewSlot
import app.bookaspace.fbs.bookings.TenantBookings
import app.bookaspace.fbs.data.TenantTimeZone
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.json.OffsetDateTimeSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

const val DEFAULT_DAYS = 31
const val MAX_DAYS = 93
const val MAX_BOOKINGS = 2000
const val MAX_SLOTS = 50

/** What a `DateTimeOffset` that was not sent is: the start of the year 1. */
private val DEFAULT_TIME: OffsetDateTime = OffsetDateTime.of(1, 1, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Bookings.Get.Request")
class BookingsGetRequest(
    /**
     * The start of a window. Left out together with [to], every booking is listed. Left out on its own,
     * the window starts [DEFAULT_DAYS] days before [to].
     */
    var from: OffsetDateTime? = null,
    /**
     * The end of a window. Left out together with [from], every booking is listed. Left out on its own,
     * the window ends [DEFAULT_DAYS] days after [from].
     */
    var to: OffsetDateTime? = null,
    var facilityId: UUID? = null,
    /** Only what this member made. */
    var bookedBy: UUID? = null,
    /** Only what the caller made. */
    var mine: Boolean = false,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Bookings.ById.Get.Request")
class BookingGetRequest(var id: UUID = UUID(0, 0))

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Bookings.ById.Delete.Request")
class BookingDeleteRequest(var id: UUID = UUID(0, 0))

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Bookings.ById.Put.Request")
class BookingPutRequest(
    var id: UUID = UUID(0, 0),
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    /** The new start. Leave both times out to keep the time it has. */
    var startDateTime: OffsetDateTime? = null,
    /** The new end. Leave both times out to keep the time it has. */
    var endDateTime: OffsetDateTime? = null,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Bookings.Post.Request")
class BookingPostRequest(
    var conduct: String? = null,
    var description: String? = null,
    /** Who to contact about the booking, as it is to be written on it. */
    var pocName: String? = null,
    var pocPhone: String? = null,
    /** What to book. More than one is booked together: all of them, or none if any can't be. */
    var slots: List<Slot> = emptyList(),
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Org.Bookings.Post.Slot")
class Slot(var facilityId: UUID = UUID(0, 0), var startDateTime: OffsetDateTime = DEFAULT_TIME, var endDateTime: OffsetDateTime = DEFAULT_TIME)

private val postValidator =
    validator<BookingPostRequest> {
        ruleFor(BookingPostRequest::conduct) { notEmpty().maximumLength(100) }
        ruleFor(BookingPostRequest::description) { maximumLength(2000) }
        ruleFor(BookingPostRequest::pocName) { maximumLength(200) }
        ruleFor(BookingPostRequest::pocPhone) { maximumLength(32) }
        ruleFor(BookingPostRequest::slots) { notEmpty().withMessage("Select at least one time slot").must { it.size <= MAX_SLOTS }.withMessage("At most $MAX_SLOTS can be booked together") }
    }

private val putValidator =
    validator<BookingPutRequest> {
        ruleFor(BookingPutRequest::conduct) { notEmpty().maximumLength(100) }
        ruleFor(BookingPutRequest::description) { maximumLength(2000) }
        ruleFor(BookingPutRequest::pocName) { maximumLength(200) }
        ruleFor(BookingPutRequest::pocPhone) { maximumLength(32) }
        ruleFor(BookingPutRequest::endDateTime) { notNull().whenever { it.startDateTime != null }.withMessage("The end is needed when changing the time.") }
        ruleFor(BookingPutRequest::startDateTime) { notNull().whenever { it.endDateTime != null }.withMessage("The start is needed when changing the time.") }
    }

/** The bookings of an organisation, `/t/{slug}/Bookings`, made, changed and cancelled by its members. */
fun registerOrgBookings(r: Routes, bookings: TenantBookings) {
    r.tenant {
        get<BookingsGetRequest>("/Bookings") { listBookings(bookings) }
        post<BookingPostRequest>("/Bookings", postValidator) { makeBookings(bookings) }
        get<BookingGetRequest>("/Bookings/{id}") { readBooking(bookings) }
        put<BookingPutRequest>("/Bookings/{id}", putValidator) { changeBooking(bookings) }
        delete<BookingDeleteRequest>("/Bookings/{id}") { cancelBooking(bookings) }
    }
}

/**
 * The bookings of an organisation, earliest first, cancelled ones left out. With no `from` and no `to`,
 * every one of them, which is what the list shows. With a window, those that share any time with it. A window is
 * at most [MAX_DAYS] days.
 */
private suspend fun EndpointContext<BookingsGetRequest>.listBookings(bookings: TenantBookings) {
    val tenantId = tenant.id
    val bookedBy: UUID? = if (req.mine) member.id else req.bookedBy

    // The list asks for everything. The timeline, and picking a time, ask for a window.
    val reqFrom = req.from
    val reqTo = req.to
    if (reqFrom == null && reqTo == null) {
        val all = bookings.listAll(tenantId, req.facilityId, bookedBy)
        return sendOk(BookingViews.toResponses(core.db, tenantContext, all))
    }

    val from = reqFrom ?: reqTo!!.minusDays(DEFAULT_DAYS.toLong())
    val to = reqTo ?: from.plusDays(DEFAULT_DAYS.toLong())
    if (!to.toInstant().isAfter(from.toInstant())) {
        addError(BookingsGetRequest::to, "The end of the window has to be after its start.", "window-invalid")
        return sendErrors(400)
    }

    if (Duration.between(from.toInstant(), to.toInstant()) > Duration.ofDays(MAX_DAYS.toLong())) {
        addError(BookingsGetRequest::to, "A window can be up to $MAX_DAYS days.", "window-too-large")
        return sendErrors(400)
    }

    val rows = bookings.list(tenantId, from.toInstant(), to.toInstant(), req.facilityId, bookedBy, MAX_BOOKINGS + 1)
    if (rows.size > MAX_BOOKINGS) {
        addError(BookingsGetRequest::to, "There are too many bookings in that window to show at once, so ask for a shorter one.", "window-too-large")
        return sendErrors(400)
    }

    sendOk(BookingViews.toResponses(core.db, tenantContext, rows))
}

private fun clean(value: String?): String? = if (value.isNullOrBlank()) null else value.trim()

/** Books one or several slots as the caller. */
private suspend fun EndpointContext<BookingPostRequest>.makeBookings(bookings: TenantBookings) {
    val tenant = tenant
    val member = member
    val zone = TenantTimeZone.of(tenant)
    val now = core.clock.instant()
    val db = core.db

    val facilities = db.select(Facilities, "WHERE TenantId = ?", tenant.id).associateBy { it.id }
    val access = db.select(FacilityUnitAccesses, "WHERE TenantId = ?", tenant.id).groupBy({ it.facilityId }, { it.unitId })

    fun addSlotError(index: Int, message: String, code: String) = addError("slots[$index]", message, code)

    for ((i, slot) in req.slots.withIndex()) {
        val facility = facilities[slot.facilityId]
        if (facility == null) {
            addSlotError(i, "There is no such facility.", "facility-unknown")
        } else if (!BookingRules.canBook(member, facility, access[facility.id].orEmpty().toSet())) {
            addSlotError(i, "You do not have permission to book ${facility.name}.", "facility-forbidden")
        }

        if (slot.startDateTime.toInstant().isBefore(now)) {
            addSlotError(i, "The start has to be in the future.", "start-past")
        }

        if (!slot.endDateTime.toInstant().isAfter(slot.startDateTime.toInstant())) {
            addSlotError(i, "The end has to be after the start.", "end-before-start")
        }

        if (!BookingRules.isOnSlot(slot.startDateTime, zone, tenant.slotMinutes) || !BookingRules.isOnSlot(slot.endDateTime, zone, tenant.slotMinutes)) {
            addSlotError(i, "Times have to be on the ${tenant.slotMinutes} minutes.", "not-on-slot")
        }
    }

    if (addedErrors.isNotEmpty()) return sendErrors(400)

    core.quotas.checkBookings(tenant.id, req.slots.size)?.let { refusal ->
        addError(refusal.reason, refusal.code)
        return sendErrors(403)
    }

    val details = BookingDetails(req.conduct!!.trim(), clean(req.description), clean(req.pocName), clean(req.pocPhone))
    val slots = req.slots.map { NewSlot(it.facilityId, it.startDateTime.toInstant(), it.endDateTime.toInstant()) }
    val result = bookings.create(tenant.id, member, details, slots)
    if (!result.succeeded) {
        for (conflict in result.conflicts) {
            addSlotError(
                conflict.index,
                conflict.withBookingId?.let { "Overlaps with booking $it." } ?: "Overlaps with slot ${conflict.withEarlierIndex!! + 1} in this request.",
                "clash",
            )
        }

        return sendErrors(409)
    }

    sendResponse(BookingViews.toResponses(core.db, tenantContext, result.created), 201)
}

private suspend fun EndpointContext<BookingGetRequest>.readBooking(bookings: TenantBookings) {
    val row = bookings.find(tenant.id, req.id) ?: return sendNotFound()
    sendOk(BookingViews.toResponses(core.db, tenantContext, listOf(row)).single())
}

/**
 * Changes what a booking says, and when it is. Whoever made it never changes, and it stays at the facility it was made
 * for. Its own booker, anyone in their unit and admins can change it.
 */
private suspend fun EndpointContext<BookingPutRequest>.changeBooking(bookings: TenantBookings) {
    val tenant = tenant
    val member = member
    val row = bookings.find(tenant.id, req.id) ?: return sendNotFound()

    val bookedBy = core.db.selectOne(TenantMembers, "WHERE Id = ? AND TenantId = ?", row.bookedByMemberId, tenant.id)
    if (!BookingRules.canManage(member, bookedBy)) {
        addError("You can only change bookings made by you or your unit.", "not-yours")
        return sendErrors(403)
    }

    val start = req.startDateTime?.toInstant()
    val end = req.endDateTime?.toInstant()
    if ((start ?: row.startUtc) != row.startUtc || (end ?: row.endUtc) != row.endUtc) {
        validateTimeChange(row.startUtc, row.endUtc, start!!, end!!, TenantTimeZone.of(tenant), tenant.slotMinutes)
        if (addedErrors.isNotEmpty()) return sendErrors(400)
    }

    val details = BookingDetails(req.conduct!!.trim(), clean(req.description), clean(req.pocName), clean(req.pocPhone))
    val result = bookings.update(tenant.id, member, row.id, details, start, end)
    if (result.notFound) return sendNotFound()

    val saved = result.updated
    if (saved == null) {
        addError(BookingPutRequest::endDateTime, "Overlaps with booking ${result.clashesWith}.", "clash")
        return sendErrors(409)
    }

    sendOk(BookingViews.toResponses(core.db, tenantContext, listOf(saved)).single())
}

/**
 * Bookings that are over can't be moved. One that hasn't started can move anywhere in the future; one that is
 * underway keeps its start and can only have its end changed.
 */
private fun EndpointContext<BookingPutRequest>.validateTimeChange(previousStart: Instant, previousEnd: Instant, start: Instant, end: Instant, zone: ZoneId, slotMinutes: Int) {
    val now = core.clock.instant()
    if (!previousEnd.isAfter(now)) {
        addError(BookingPutRequest::startDateTime, "This booking is over, so its time can no longer be changed.", "over")
        return
    }

    if (!end.isAfter(start)) {
        addError(BookingPutRequest::endDateTime, "The end has to be after the start.", "end-before-start")
    }

    if (start != previousStart) {
        if (!previousStart.isAfter(now)) {
            addError(BookingPutRequest::startDateTime, "This booking has started, so only its end can be changed.", "started")
        } else if (start.isBefore(now)) {
            addError(BookingPutRequest::startDateTime, "The start has to be in the future.", "start-past")
        }
    }

    if (!end.isAfter(now)) {
        addError(BookingPutRequest::endDateTime, "The end has to be in the future.", "end-past")
    }

    if (!BookingRules.isOnSlot(start.atOffset(java.time.ZoneOffset.UTC), zone, slotMinutes) || !BookingRules.isOnSlot(end.atOffset(java.time.ZoneOffset.UTC), zone, slotMinutes)) {
        addError(BookingPutRequest::startDateTime, "Times have to be on the $slotMinutes minutes.", "not-on-slot")
    }
}

/** Cancels a booking, which is kept. Its own booker, anyone in their unit and admins can. */
private suspend fun EndpointContext<BookingDeleteRequest>.cancelBooking(bookings: TenantBookings) {
    val tenant = tenant
    val member = member
    val row = bookings.find(tenant.id, req.id) ?: return sendNotFound()

    val bookedBy = core.db.selectOne(TenantMembers, "WHERE Id = ? AND TenantId = ?", row.bookedByMemberId, tenant.id)
    if (!BookingRules.canManage(member, bookedBy)) {
        addError("You can only cancel bookings made by you or your unit.", "not-yours")
        return sendErrors(403)
    }

    // Somebody else cancelled it in the meantime
    if (!bookings.cancel(tenant.id, member, row.id)) return sendNotFound()

    sendNoContent()
}
