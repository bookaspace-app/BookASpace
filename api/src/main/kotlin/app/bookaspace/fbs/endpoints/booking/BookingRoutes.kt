@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.fbs.endpoints.booking

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.dtos.BookingSlot
import app.bookaspace.fbs.dtos.BookingWithUser
import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.events.BookingCreatedEvent
import app.bookaspace.fbs.events.BookingDeletedEvent
import app.bookaspace.fbs.events.BookingUpdatedEvent
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.http.validator
import app.bookaspace.fbs.json.OffsetDateTimeSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** `default(DateTimeOffset)`: what a time that a request did not have is. */
private val NO_TIME: OffsetDateTime = OffsetDateTime.of(1, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

/** The most bookings one batch can make. */
const val MAX_SLOTS = 50

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Booking.Post.Request")
class PostRequest(
    var conduct: String? = null,
    var description: String? = null,
    var facilityName: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var startDateTime: OffsetDateTime = NO_TIME,
    var endDateTime: OffsetDateTime = NO_TIME,
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Booking.Batch.Post.Request")
class BatchRequest(
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var slots: List<BookingSlot> = emptyList(),
)

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Booking.ById.Get.Request")
class GetRequest(var id: UUID = UUID(0, 0))

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Booking.ById.Delete.Request")
class DeleteRequest(var id: UUID = UUID(0, 0))

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Booking.ById.Post.Request")
class UpdateRequest(
    var id: UUID = UUID(0, 0),
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    /** New start of the booking. Leave both times out to keep the current time slot. */
    var startDateTime: OffsetDateTime? = null,
    /** New end of the booking. Leave both times out to keep the current time slot. */
    var endDateTime: OffsetDateTime? = null,
)

/** `Instant`s are compared, as `DateTimeOffset`s are, whatever offset they were written with. */
private fun OffsetDateTime?.instant(): Instant? = this?.toInstant()

/**
 * The endpoints of the bookings of the phone number sign-in, which are the bookings of the tenant named by `Storage:TenantSlug`:
 * `GET /Booking`, `POST /Booking`, `POST /Booking/Batch`, `GET`, `POST` and `DELETE /Booking/{Id}`.
 */
fun registerBooking(r: Routes, core: CoreServices) {
    val clock = core.clock

    val postValidator = validator<PostRequest> {
        ruleFor(PostRequest::startDateTime) { must { it.instant()!! >= clock.instant() }.withMessage("Start Date Time must be in the future") }
        ruleFor(PostRequest::endDateTime) { must { req, _ -> req.endDateTime.instant()!! > req.startDateTime.instant()!! }.withMessage("End time must be after start time") }
        ruleFor(PostRequest::startDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
        ruleFor(PostRequest::endDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
        ruleFor(PostRequest::conduct) { notEmpty().maximumLength(100) }
    }

    val batchValidator = validator<BatchRequest> {
        ruleFor(BatchRequest::conduct) { notEmpty().maximumLength(100) }

        ruleFor(BatchRequest::slots) {
            notEmpty().withMessage("Select at least one time slot")
            must { it.size <= MAX_SLOTS }.withMessage("A batch can have at most $MAX_SLOTS bookings")
        }

        ruleForEach(BatchRequest::slots) {
            ruleFor(BookingSlot::facilityName) { notEmpty() }
            ruleFor(BookingSlot::startDateTime) { must { it.instant()!! >= clock.instant() }.withMessage("Start Date Time must be in the future") }
            ruleFor(BookingSlot::endDateTime) { must { slot, end -> end.instant()!! > slot.startDateTime.instant()!! }.withMessage("End time must be after start time") }
            ruleFor(BookingSlot::startDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
            ruleFor(BookingSlot::endDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
        }
    }

    val updateValidator = validator<UpdateRequest> {
        ruleFor(UpdateRequest::conduct) { notEmpty().maximumLength(100) }

        ruleFor(UpdateRequest::endDateTime) { notNull().whenever { it.startDateTime != null }.withMessage("End time is required when changing the time slot") }

        ruleFor(UpdateRequest::startDateTime) { notNull().whenever { it.endDateTime != null }.withMessage("Start time is required when changing the time slot") }

        // When both are there
        val both: (UpdateRequest) -> Boolean = { it.startDateTime != null && it.endDateTime != null }
        ruleFor(UpdateRequest::endDateTime) { must { req, end -> end.instant()!! > req.startDateTime.instant()!! }.withMessage("End time must be after start time").whenever(both) }
        ruleFor(UpdateRequest::startDateTime) { must { it!!.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals").whenever(both) }
        ruleFor(UpdateRequest::endDateTime) { must { it!!.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals").whenever(both) }
    }

    r.cookie {
        get("/Booking") { listBookings() }
        get<GetRequest>("/Booking/{Id:guid}") { getBooking() }
    }

    r.cookie(claim = "Phone") {
        post<PostRequest>("/Booking", postValidator) { createBooking() }
        post<BatchRequest>("/Booking/Batch", batchValidator) { createBatch() }
        post<UpdateRequest>("/Booking/{Id:guid}", updateValidator) { updateBooking() }
        delete<DeleteRequest>("/Booking/{Id:guid}") { deleteBooking() }
    }
}

/** `Send.CreatedAtAsync<Booking.ById.Get.Endpoint>(new { booking.Id }, booking, verb: Http.GET)`: `201`, the booking, and where to get it. */
private suspend fun EndpointContext<*>.sendCreated(booking: Booking) {
    val request = call.request
    val host = request.headers["Host"] ?: "${request.local.serverHost}:${request.local.serverPort}"
    setHeader("Location", "${request.local.scheme}://$host/Booking/${booking.id}")
    sendResponse(booking, 201)
}

internal fun bookingWithUser(booking: Booking, user: app.bookaspace.fbs.entities.User?) =
    BookingWithUser(
        id = booking.id,
        facilityName = booking.facilityName,
        conduct = booking.conduct,
        description = booking.description,
        pocName = booking.pocName,
        pocPhone = booking.pocPhone,
        startDateTime = booking.startDateTime,
        endDateTime = booking.endDateTime,
        user = user,
    )

/**
 * A time from the query string as `Query<DateTime?>` reads it: with an offset it is that moment, without one it is a time in the server's own time zone.
 * Nothing, or what is not a time, is none.
 */
private fun parseDateTime(text: String?): Instant? {
    if (text.isNullOrBlank()) return null
    val value = text.trim()
    return try {
        OffsetDateTime.parse(value).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant()
        } catch (_: DateTimeParseException) {
            try {
                java.time.LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault()).toInstant()
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }
}

private suspend fun EndpointContext<NoRequest>.listBookings() {
    var all = core.slices.legacyBookings.bookingService.list()

    val userPhone = call.request.queryParameters["userPhone"]?.takeIf { it.isNotEmpty() }
    if (userPhone != null) {
        all = all.filter { it.userPhone == userPhone }
    }

    val startsAfter = parseDateTime(call.request.queryParameters["startsAfter"])
    if (startsAfter != null) {
        all = all.filter { it.startDateTime != null && it.startDateTime!!.toInstant() >= startsAfter }
    }

    val users = core.userRepository.getByPhone()
    val withUser = all.map { bookingWithUser(it, users[it.userPhone ?: ""]) }

    sendOk(withUser.sortedWith(compareByDescending { it.startDateTime?.toInstant() }))
}

private suspend fun EndpointContext<GetRequest>.getBooking() {
    val booking = core.slices.legacyBookings.bookingService.find(req.id)
    if (booking == null) {
        sendNotFound()
        return
    }

    val user = core.userRepository.get { it.phone == booking.userPhone }
    sendOk(bookingWithUser(booking, user))
}

private suspend fun EndpointContext<PostRequest>.createBooking() {
    val bookingService = core.slices.legacyBookings.bookingService
    val phone = principal?.claim("Phone")

    val facility = core.facilityRepository.find { it.name == req.facilityName }
    if (facility?.scope == null) {
        sendNotFound()
        return
    }

    val user = core.userRepository.get { it.phone == phone }
    val unit = user.unit ?: throw IllegalStateException("User must have unit specified in order to book facilities.")

    if (!facility.availableForAll && !facility.scope!!.contains(unit)) {
        addError(PostRequest::facilityName, "You do not have permission to book this facility")
        sendErrors()
        return
    }

    val booking = Booking(
        startDateTime = req.startDateTime,
        endDateTime = req.endDateTime,
        conduct = req.conduct,
        description = req.description,
        facilityName = req.facilityName,
        pocName = req.pocName,
        pocPhone = req.pocPhone,
        userPhone = phone,
    )

    val result = bookingService.create(listOf(booking))
    if (!result.succeeded) {
        addError(PostRequest::endDateTime, "Overlaps with booking ${result.conflicts[0].withBookingId}")
        sendErrors()
        return
    }

    core.slices.legacyBookings.publisher.publish(
        BookingCreatedEvent(
            id = booking.id,
            facilityName = booking.facilityName,
            conduct = booking.conduct,
            description = booking.description,
            pocName = booking.pocName,
            pocPhone = booking.pocPhone,
            startDateTime = booking.startDateTime,
            endDateTime = booking.endDateTime,
            userPhone = booking.userPhone,
        ),
    )

    sendCreated(booking)
}

/**
 * Creates several bookings with the same details in one go. The batch is all or nothing:
 * if any slot clashes or can't be booked, none of them are created.
 */
private suspend fun EndpointContext<BatchRequest>.createBatch() {
    val bookingService = core.slices.legacyBookings.bookingService
    val phone = principal?.claim("Phone")

    val user = core.userRepository.get { it.phone == phone }
    val unit = user.unit ?: throw IllegalStateException("User must have unit specified in order to book facilities.")

    val facilities = core.facilityRepository.getList()
    for (i in req.slots.indices) {
        val matching = facilities.filter { it.name == req.slots[i].facilityName }
        if (matching.size > 1) throw IllegalStateException("Sequence contains more than one matching element")
        val facility = matching.firstOrNull()
        if (facility?.scope == null) {
            addSlotError(i, "${req.slots[i].facilityName} does not exist", "EX12")
        } else if (!facility.availableForAll && !facility.scope!!.contains(unit)) {
            addSlotError(i, "You do not have permission to book ${facility.name}", "EX13")
        }
    }

    if (addedErrors.isNotEmpty()) return sendErrors()

    val bookings = req.slots.map { slot ->
        Booking(
            startDateTime = slot.startDateTime,
            endDateTime = slot.endDateTime,
            conduct = req.conduct,
            description = req.description,
            facilityName = slot.facilityName,
            pocName = req.pocName,
            pocPhone = req.pocPhone,
            userPhone = phone,
        )
    }

    if (!bookings.all(bookingService::canStore)) {
        addError(BatchRequest::description, "Event information is too long.", "EX14")
    }

    if (addedErrors.isNotEmpty()) return sendErrors()

    val result = bookingService.create(bookings)
    for (conflict in result.conflicts) {
        if (conflict.withBookingId != null) {
            addSlotError(conflict.index, "Overlaps with booking ${conflict.withBookingId}", "EX10")
        } else {
            addSlotError(conflict.index, "Overlaps with slot ${conflict.withEarlierIndex!! + 1} in this batch", "EX11")
        }
    }

    if (addedErrors.isNotEmpty()) return sendErrors()

    for (booking in bookings) {
        core.slices.legacyBookings.publisher.publish(
            BookingCreatedEvent(
                id = booking.id,
                facilityName = booking.facilityName,
                conduct = booking.conduct,
                description = booking.description,
                pocName = booking.pocName,
                pocPhone = booking.pocPhone,
                startDateTime = booking.startDateTime,
                endDateTime = booking.endDateTime,
                userPhone = booking.userPhone,
            ),
        )
    }

    sendOk(bookings)
}

private fun EndpointContext<BatchRequest>.addSlotError(index: Int, message: String, code: String) {
    addError("slots[$index]", message, code)
}

private suspend fun EndpointContext<DeleteRequest>.deleteBooking() {
    val bookingService = core.slices.legacyBookings.bookingService
    val phone = principal?.claim("Phone")

    val booking = bookingService.find(req.id)
    if (booking == null) {
        sendNotFound()
        return
    }

    val bookedBy = core.userRepository.find { it.phone == booking.userPhone }
    val currentUser = core.userRepository.get { it.phone == phone }

    // Anyone in the same unit can cancel each other's bookings. Admins can cancel any booking.
    if (!currentUser.isAdmin && !currentUser.canManageBookingsOf(bookedBy)) {
        addError("You can only cancel bookings made by your unit.")
        sendErrors(403)
        return
    }

    bookingService.delete(booking.id, phone!!)
    core.slices.legacyBookings.publisher.publish(
        BookingDeletedEvent(
            id = booking.id,
            facilityName = booking.facilityName,
            conduct = booking.conduct,
            description = booking.description,
            pocName = booking.pocName,
            pocPhone = booking.pocPhone,
            startDateTime = booking.startDateTime,
            endDateTime = booking.endDateTime,
            userPhone = booking.userPhone,
            cancelledByPhone = phone,
        ),
    )

    sendNoContent()
}

private suspend fun EndpointContext<UpdateRequest>.updateBooking() {
    val bookingService = core.slices.legacyBookings.bookingService
    val phone = principal?.claim("Phone")

    var booking = bookingService.find(req.id)
    if (booking == null) {
        sendNotFound()
        return
    }

    val bookingCreatedBy = core.userRepository.find { it.phone == booking!!.userPhone }
    val currentUser = core.userRepository.get { it.phone == phone }

    if (!currentUser.canManageBookingsOf(bookingCreatedBy)) {
        addError("You can only update bookings made by your unit.")
        sendErrors(403)
        return
    }

    val previousStartDateTime = booking.startDateTime
    val previousEndDateTime = booking.endDateTime
    val startDateTime = req.startDateTime ?: booking.startDateTime
    val endDateTime = req.endDateTime ?: booking.endDateTime
    val timeChanged = startDateTime.instant() != previousStartDateTime.instant() || endDateTime.instant() != previousEndDateTime.instant()

    if (timeChanged) {
        validateTimeChange(previousStartDateTime, previousEndDateTime, startDateTime!!, endDateTime!!)
        if (addedErrors.isNotEmpty()) return sendErrors()
    }

    val updated = Booking(
        id = booking.id,
        facilityName = booking.facilityName,
        startDateTime = startDateTime,
        endDateTime = endDateTime,
        conduct = req.conduct,
        description = req.description,
        pocName = req.pocName,
        pocPhone = req.pocPhone,
        userPhone = phone,
    )

    if (!bookingService.canStore(updated)) {
        addError(UpdateRequest::description, "Event information is too long.")
        return sendErrors()
    }

    val result = bookingService.update(updated, phone!!, checkForClash = timeChanged)
    val saved = result.updated
    if (saved == null) {
        addError(UpdateRequest::endDateTime, "Overlaps with booking ${result.clashesWith}")
        sendErrors()
        return
    }

    booking = saved

    core.slices.legacyBookings.publisher.publish(
        BookingUpdatedEvent(
            id = booking.id,
            facilityName = booking.facilityName,
            conduct = booking.conduct,
            description = booking.description,
            pocName = booking.pocName,
            pocPhone = booking.pocPhone,
            startDateTime = booking.startDateTime,
            endDateTime = booking.endDateTime,
            previousStartDateTime = if (timeChanged) previousStartDateTime else null,
            previousEndDateTime = if (timeChanged) previousEndDateTime else null,
            userPhone = booking.userPhone,
        ),
    )

    sendCreated(booking)
}

/**
 * Bookings that are over can't be moved. A booking that hasn't started can move anywhere in
 * the future; one that is underway keeps its start and can only have its end changed.
 */
private fun EndpointContext<UpdateRequest>.validateTimeChange(
    previousStartDateTime: OffsetDateTime?,
    previousEndDateTime: OffsetDateTime?,
    startDateTime: OffsetDateTime,
    endDateTime: OffsetDateTime,
) {
    val now = core.clock.instant()

    if (previousEndDateTime!!.toInstant() <= now) {
        addError(UpdateRequest::startDateTime, "This booking is over, so its time can no longer be changed")
        return
    }

    if (startDateTime.instant() != previousStartDateTime.instant() && startDateTime.toInstant() < now) {
        addError(
            UpdateRequest::startDateTime,
            if (previousStartDateTime!!.toInstant() <= now) {
                "This booking has started, so only its end time can be changed"
            } else {
                "Start Date Time must be in the future"
            },
        )
    }

    if (endDateTime.toInstant() <= now) {
        addError(UpdateRequest::endDateTime, "End time must be in the future")
    }
}
