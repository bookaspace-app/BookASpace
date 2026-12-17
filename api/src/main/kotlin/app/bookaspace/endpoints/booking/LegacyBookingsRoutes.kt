package app.bookaspace.endpoints.booking

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.AuthProviders
import app.bookaspace.auth.Principal
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingDetails
import app.bookaspace.bookings.BookingRules
import app.bookaspace.bookings.NewSlot
import app.bookaspace.facilities.Facility
import app.bookaspace.http.GENERAL_ERRORS
import app.bookaspace.http.Invalid
import app.bookaspace.http.ValidationFailure
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.uuid
import app.bookaspace.http.validator
import app.bookaspace.members.Member
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.util.getOrFail
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

/** The most each column of a booking holds. */
private const val DESCRIPTION_LENGTH = 2000
private const val CONTACT_NAME_LENGTH = 200
private const val CONTACT_PHONE_LENGTH = 32

/**
 * The endpoints of the phone number sign-in that are about bookings, for the organisation named by `Storage:TenantSlug`: `/Facility`, `/Facility/{name}/TimeSlots`,
 * `/Booking`, `/Booking/Batch`, `/Booking/{id}` and `/Admin/Bookings`. The cookie says who is making the request, by phone number.
 */
fun Route.legacyBookingsRoutes(core: CoreServices) {
    val bookings = core.slices.orgBookings.tenantBookings

    suspend fun directory(): PhoneDirectory {
        val tenant = core.phoneUsers.tenant()
        return PhoneDirectory(tenant, core.repos.facilities.ofTenant(tenant.id), core.repos.members.ofTenant(tenant.id), core.repos.tenants.teams(tenant.id))
    }

    /** Somebody who is signed in with a phone number that is not a member's is a server error, as it always was. */
    suspend fun RoutingContext.signedIn(directory: PhoneDirectory): Member = directory.memberByPhone(call.phone)

    /** For the endpoints of admins: anybody else is a server error, as it always was. */
    suspend fun RoutingContext.signedInAdmin(directory: PhoneDirectory, what: String): Member =
        directory.memberByPhone(call.phone).also { if (!it.isAdmin) throw IllegalStateException(what) }

    suspend fun activeBooking(tenantId: UUID, id: UUID): Booking? = bookings.find(tenantId, id)

    authenticate(AuthProviders.SESSION) {
        get("/Facility") {
            val directory = directory()
            val member = signedIn(directory)
            if (member.teamId == null) throw IllegalStateException("User needs to have a team in order to retrieve facility list.")

            call.respond(directory.facilities.filter { it.isBookable && it.isBookableBy(member.teamId) }.map(directory::facility))
        }

        get("/Facility/{name}/TimeSlots") {
            val start = call.queryTime("startTime")
            val end = call.queryTime("endTime")
            if (start >= end || start.minute % 30 != 0 || end.minute % 30 != 0) {
                throw IllegalStateException("Either the start time is greater than end time, or the time values provided are not in the correct intervals.")
            }

            val directory = directory()
            val name = call.parameters.getOrFail("name")
            val facility = directory.facilities.singleOrNull { it.name == name } ?: throw NoSuchElementException("Sequence contains no matching element")
            val shown = bookings.list(directory.tenant.id, start.toInstant(), end.toInstant(), facility.id, null, Int.MAX_VALUE).map(directory::bookingWithUser)

            val slots = generateSequence(start) { it.plusMinutes(30) }.takeWhile { it < end }.map { from ->
                val to = from.plusMinutes(30)
                val inSlot = shown.filter { it.startDateTime!!.toInstant() < to.toInstant() && it.endDateTime!!.toInstant() > from.toInstant() }
                if (inSlot.size > 1) throw IllegalStateException("Sequence contains more than one matching element")
                PhoneTimeSlot(from, to, inSlot.firstOrNull())
            }
            call.respond(slots.toList())
        }

        get("/Booking") {
            val directory = directory()
            val userPhone = call.request.queryParameters["userPhone"]?.takeIf { it.isNotEmpty() }
            val startsAfter = parseDateTime(call.request.queryParameters["startsAfter"])

            val all = bookings.listAll(directory.tenant.id, null, null)
                .filter { (startsAfter == null || it.startsAt >= startsAfter) && (userPhone == null || directory.bookerPhone(it) == userPhone) }
            call.respond(all.sortedByDescending { it.startsAt }.map(directory::bookingWithUser))
        }

        get("/Booking/{id}") {
            val directory = directory()
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(directory.bookingWithUser(booking))
        }

        postJson<PostRequest>("/Booking", postValidator(core)) { request ->
            val directory = directory()
            val member = signedIn(directory)
            val facility = directory.facilities.singleOrNull { it.name == request.facilityName }?.takeIf { it.isBookable } ?: return@postJson call.respond(HttpStatusCode.NotFound)
            val teamId = member.teamId ?: throw IllegalStateException("User must have team specified in order to book facilities.")
            if (!facility.isBookableBy(teamId)) throw Invalid(listOf(ValidationFailure("facilityName", "You do not have permission to book this facility")))

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            val result = bookings.create(directory.tenant.id, member, details, listOf(NewSlot(facility.id, request.startDateTime.toInstant(), request.endDateTime.toInstant())))
            if (!result.succeeded) throw Invalid(listOf(ValidationFailure("endDateTime", "Overlaps with booking ${result.conflicts[0].withBookingId}")))

            val created = result.created.single()
            call.response.header(HttpHeaders.Location, call.locationOf(created))
            call.respond(HttpStatusCode.Created, directory.booking(created))
        }

        postJson<BatchRequest>("/Booking/Batch", batchValidator(core)) { request ->
            val directory = directory()
            val member = signedIn(directory)
            val teamId = member.teamId ?: throw IllegalStateException("User must have team specified in order to book facilities.")

            val failures = mutableListOf<ValidationFailure>()
            val slots = mutableListOf<NewSlot>()
            for ((i, slot) in request.slots.withIndex()) {
                val facility = directory.facilities.singleOrNull { it.name == slot.facilityName }?.takeIf { it.isBookable }
                when {
                    facility == null -> failures += ValidationFailure("slots[$i]", "${slot.facilityName} does not exist", "EX12")
                    !facility.isBookableBy(teamId) -> failures += ValidationFailure("slots[$i]", "You do not have permission to book ${facility.name}", "EX13")
                    else -> slots += NewSlot(facility.id, slot.startDateTime.toInstant(), slot.endDateTime.toInstant())
                }
            }
            if (failures.isNotEmpty()) throw Invalid(failures)

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            if (!details.fits()) throw Invalid(listOf(ValidationFailure("description", "Event information is too long.", "EX14")))

            val result = bookings.create(directory.tenant.id, member, details, slots)
            if (!result.succeeded) {
                throw Invalid(
                    result.conflicts.map {
                        if (it.withBookingId != null) {
                            ValidationFailure("slots[${it.index}]", "Overlaps with booking ${it.withBookingId}", "EX10")
                        } else {
                            ValidationFailure("slots[${it.index}]", "Overlaps with slot ${it.withEarlierIndex!! + 1} in this batch", "EX11")
                        }
                    },
                )
            }

            call.respond(result.created.map(directory::booking))
        }

        postJson<UpdateRequest>("/Booking/{id}", updateValidator) { request ->
            val directory = directory()
            val member = signedIn(directory)
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@postJson call.respond(HttpStatusCode.NotFound)
            if (!member.isInTeamOf(directory.currentMember(booking.bookedByMemberId))) throw forbidden("You can only update bookings made by your team.")

            val start = request.startDateTime?.toInstant()
            val end = request.endDateTime?.toInstant()
            if ((start ?: booking.startsAt) != booking.startsAt || (end ?: booking.endsAt) != booking.endsAt) {
                validateTimeChange(booking, start!!, end!!, core.clock.instant())
            }

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            if (!details.fits()) throw Invalid(listOf(ValidationFailure("description", "Event information is too long.")))

            val result = bookings.update(directory.tenant.id, member, booking.id, details, start, end)
            if (result.notFound) return@postJson call.respond(HttpStatusCode.NotFound)
            val saved = result.updated ?: throw Invalid(listOf(ValidationFailure("endDateTime", "Overlaps with booking ${result.clashesWith}")))

            call.response.header(HttpHeaders.Location, call.locationOf(saved))
            call.respond(HttpStatusCode.Created, directory.booking(saved))
        }

        delete("/Booking/{id}") {
            val directory = directory()
            val member = signedIn(directory)
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@delete call.respond(HttpStatusCode.NotFound)

            // Anyone in the same team can cancel each other's bookings. Admins can cancel any booking.
            if (!BookingRules.canManage(member, directory.currentMember(booking.bookedByMemberId))) throw forbidden("You can only cancel bookings made by your team.")

            bookings.cancel(directory.tenant.id, member, booking.id)
            call.respond(HttpStatusCode.NoContent)
        }

        get("/Admin/Bookings") {
            val directory = directory()
            signedInAdmin(directory, "You do not have permission to access admin bookings.")

            call.respond(bookings.listAll(directory.tenant.id, null, null).sortedByDescending { it.startsAt }.map(directory::bookingWithUser))
        }

        get("/Admin/Bookings/{id}") {
            val directory = directory()
            signedInAdmin(directory, "You do not have permission to access this booking.")

            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(directory.bookingWithUser(booking))
        }

        putJson<AdminEditRequest>("/Admin/Bookings/{id}") { request ->
            val directory = directory()
            val admin = signedInAdmin(directory, "You do not have permission to edit bookings.")
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: throw IllegalStateException("Booking does not exist.")

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            val saved = bookings.update(directory.tenant.id, admin, booking.id, details, null, null).updated ?: throw NoSuchElementException("Booking ${booking.id} does not exist.")
            call.respond(directory.booking(saved))
        }

        delete("/Admin/Bookings/{id}") {
            val directory = directory()
            val admin = signedInAdmin(directory, "You do not have permission to delete bookings.")
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: throw IllegalStateException("Booking does not exist.")

            bookings.cancel(directory.tenant.id, admin, booking.id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

/** Whether somebody can book something that is for nobody: no, which is how `/Facility` has always been, and a facility like that does not exist to a booking. */
private val Facility.isBookable: Boolean get() = isAvailableToAll || teamIds.isNotEmpty()

/** Whether this is who made the booking, or in their team. */
private fun Member.isInTeamOf(bookedBy: Member?): Boolean = id == bookedBy?.id || (teamId != null && teamId == bookedBy?.teamId)

private fun BookingDetails.fits(): Boolean =
    (description?.length ?: 0) <= DESCRIPTION_LENGTH && (contactName?.length ?: 0) <= CONTACT_NAME_LENGTH && (contactPhone?.length ?: 0) <= CONTACT_PHONE_LENGTH

private fun forbidden(reason: String) = Invalid(listOf(ValidationFailure(GENERAL_ERRORS, reason)), status = 403)

/** The phone number the cookie was made for. */
private val ApplicationCall.phone: String get() = principal<Principal>()?.claim("Phone") ?: throw IllegalStateException("User does not exist")

/** Where to get the booking: the same host the request came to. */
private fun ApplicationCall.locationOf(booking: Booking): String {
    val host = request.headers[HttpHeaders.Host] ?: "${request.local.serverHost}:${request.local.serverPort}"
    return "${request.local.scheme}://$host/Booking/${booking.id}"
}

private fun ApplicationCall.queryTime(name: String): OffsetDateTime =
    request.queryParameters[name]?.let { text ->
        try {
            OffsetDateTime.parse(text)
        } catch (_: DateTimeParseException) {
            throw Invalid(listOf(ValidationFailure(name, "'$name' is not a valid time.")))
        }
    } ?: OffsetDateTime.MIN

/**
 * A time from the query string: with an offset it is that moment, without one it is a time in the server's own time zone. Nothing, or what is not a time, is none.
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
                LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault()).toInstant()
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }
}

/**
 * Bookings that are over can't be moved. A booking that hasn't started can move anywhere in the future; one that is underway keeps its start and can only have
 * its end changed.
 */
private fun validateTimeChange(booking: Booking, start: Instant, end: Instant, now: Instant) {
    val failures = mutableListOf<ValidationFailure>()
    if (booking.endsAt <= now) {
        failures += ValidationFailure("startDateTime", "This booking is over, so its time can no longer be changed")
    } else {
        if (start != booking.startsAt && start < now) {
            failures += ValidationFailure(
                "startDateTime",
                if (booking.startsAt <= now) "This booking has started, so only its end time can be changed" else "Start Date Time must be in the future",
            )
        }
        if (end <= now) failures += ValidationFailure("endDateTime", "End time must be in the future")
    }
    if (failures.isNotEmpty()) throw Invalid(failures)
}

private fun postValidator(core: CoreServices) =
    validator<PostRequest> {
        ruleFor(PostRequest::startDateTime) { must { it.toInstant() >= core.clock.instant() }.withMessage("Start Date Time must be in the future") }
        ruleFor(PostRequest::endDateTime) { must { req, _ -> req.endDateTime.toInstant() > req.startDateTime.toInstant() }.withMessage("End time must be after start time") }
        ruleFor(PostRequest::startDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
        ruleFor(PostRequest::endDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
        ruleFor(PostRequest::title) { notEmpty().maximumLength(100) }
    }

private fun batchValidator(core: CoreServices) =
    validator<BatchRequest> {
        ruleFor(BatchRequest::title) { notEmpty().maximumLength(100) }

        ruleFor(BatchRequest::slots) {
            notEmpty().withMessage("Select at least one time slot")
            must { it.size <= MAX_SLOTS }.withMessage("A batch can have at most $MAX_SLOTS bookings")
        }

        ruleForEach(BatchRequest::slots) {
            ruleFor(BookingSlot::facilityName) { notEmpty() }
            ruleFor(BookingSlot::startDateTime) { must { it.toInstant() >= core.clock.instant() }.withMessage("Start Date Time must be in the future") }
            ruleFor(BookingSlot::endDateTime) { must { slot, end -> end.toInstant() > slot.startDateTime.toInstant() }.withMessage("End time must be after start time") }
            ruleFor(BookingSlot::startDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
            ruleFor(BookingSlot::endDateTime) { must { it.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals") }
        }
    }

private val updateValidator =
    validator<UpdateRequest> {
        ruleFor(UpdateRequest::title) { notEmpty().maximumLength(100) }

        ruleFor(UpdateRequest::endDateTime) { notNull().whenever { it.startDateTime != null }.withMessage("End time is required when changing the time slot") }

        ruleFor(UpdateRequest::startDateTime) { notNull().whenever { it.endDateTime != null }.withMessage("Start time is required when changing the time slot") }

        // When both are there
        val both: (UpdateRequest) -> Boolean = { it.startDateTime != null && it.endDateTime != null }
        ruleFor(UpdateRequest::endDateTime) { must { req, end -> end!!.toInstant() > req.startDateTime!!.toInstant() }.withMessage("End time must be after start time").whenever(both) }
        ruleFor(UpdateRequest::startDateTime) { must { it!!.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals").whenever(both) }
        ruleFor(UpdateRequest::endDateTime) { must { it!!.minute % 30 == 0 }.withMessage("Duration must be in 30 minute intervals").whenever(both) }
    }
