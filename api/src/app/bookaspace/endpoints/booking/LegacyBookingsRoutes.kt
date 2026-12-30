package app.bookaspace.endpoints.booking

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.AuthProviders
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingDetails
import app.bookaspace.bookings.BookingRules
import app.bookaspace.bookings.TITLE_LENGTH
import app.bookaspace.bookings.MAX_SLOTS
import app.bookaspace.bookings.NewSlot
import app.bookaspace.endpoints.BookingPostRequest
import app.bookaspace.endpoints.BookingPutRequest
import app.bookaspace.facilities.Facility
import app.bookaspace.http.GENERAL_ERRORS
import app.bookaspace.http.Invalid
import app.bookaspace.http.ProblemError
import app.bookaspace.http.postJson
import app.bookaspace.http.putJson
import app.bookaspace.http.queryTime
import app.bookaspace.http.uuid
import app.bookaspace.http.Problems
import app.bookaspace.http.Rules
import app.bookaspace.legacy.phone
import app.bookaspace.members.Member
import app.bookaspace.openapi.named
import app.bookaspace.openapi.needsSignIn
import app.bookaspace.openapi.query
import app.bookaspace.openapi.refuses
import app.bookaspace.openapi.responds
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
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
import kotlin.reflect.KProperty1

/**
 * The endpoints of the phone number sign-in that are about bookings, for the organisation named by `PHONE_TENANT_SLUG`: `/facility`, `/facility/{name}/time-slots`,
 * `/booking`, `/booking/batch`, `/booking/{id}` and `/admin/bookings`. The cookie says who is making the request, by phone number.
 */
fun Route.legacyBookingsRoutes(core: CoreServices) {
    val bookings = core.tenantBookings

    suspend fun directory(): PhoneDirectory {
        val tenant = core.phoneUsers.tenant()
        return PhoneDirectory(tenant, core.repos.facilities.ofTenant(tenant.id), core.repos.members.ofTenant(tenant.id), core.repos.tenants.teams(tenant.id))
    }

    /** Somebody who is signed in with a phone number that is not a member's is a server error. */
    suspend fun RoutingContext.signedIn(directory: PhoneDirectory): Member = directory.memberByPhone(call.phone)

    /** For the endpoints of admins: anybody else is a server error. */
    suspend fun RoutingContext.signedInAdmin(directory: PhoneDirectory, what: String): Member =
        directory.memberByPhone(call.phone).also { if (!it.isAdmin) throw IllegalStateException(what) }

    suspend fun activeBooking(tenantId: UUID, id: UUID): Booking? = bookings.find(tenantId, id)

    authenticate(AuthProviders.SESSION) {
        get("/facility") {
            val directory = directory()
            val member = signedIn(directory)
            if (member.teamId == null) throw IllegalStateException("User needs to have a team in order to retrieve facility list.")

            call.respond(directory.facilities.filter { it.isBookable && it.isBookableBy(member.teamId) }.map(directory::facility))
        }

        get("/facility/{name}/time-slots") {
            val start = call.queryTime("startTime", "'startTime' is not a valid time.") ?: OffsetDateTime.MIN
            val end = call.queryTime("endTime", "'endTime' is not a valid time.") ?: OffsetDateTime.MIN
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
            .query<OffsetDateTime>("startTime", "On the half hour", required = true)
            .query<OffsetDateTime>("endTime", "On the half hour, after `startTime`", required = true)
            .named("FacilityTimeSlotsGetEndpoint")

        get("/booking") {
            val directory = directory()
            val userPhone = call.request.queryParameters["userPhone"]?.takeIf { it.isNotEmpty() }
            val startsAfter = parseDateTime(call.request.queryParameters["startsAfter"])

            val all = bookings.listAll(directory.tenant.id, null, null)
                .filter { (startsAfter == null || it.startsAt >= startsAfter) && (userPhone == null || directory.bookerPhone(it) == userPhone) }
            call.respond(all.sortedByDescending { it.startsAt }.map(directory::bookingWithUser))
        }

        get("/booking/{id}") {
            val directory = directory()
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(directory.bookingWithUser(booking))
        }

        postJson<PostRequest>("/booking", postRules(core)) { request ->
            val directory = directory()
            val member = signedIn(directory)
            val facility = directory.facilities.singleOrNull { it.name == request.facilityName }?.takeIf { it.isBookable } ?: return@postJson call.respond(HttpStatusCode.NotFound)
            val teamId = member.teamId ?: throw IllegalStateException("User must have team specified in order to book facilities.")
            if (!facility.isBookableBy(teamId)) throw Invalid(listOf(ProblemError("facilityName", "You do not have permission to book this facility")))

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            val result = bookings.create(directory.tenant.id, member, details, listOf(NewSlot(facility.id, request.startDateTime.toInstant(), request.endDateTime.toInstant())))
            if (!result.succeeded) throw Invalid(listOf(ProblemError("endDateTime", "Overlaps with booking ${result.conflicts[0].withBookingId}")))

            val created = result.created.single()
            call.response.header(HttpHeaders.Location, call.locationOf(created))
            call.respond(HttpStatusCode.Created, directory.booking(created))
        }.responds<PhoneBooking>(HttpStatusCode.Created)

        postJson<BookingPostRequest<BookingSlot>>("/booking/batch", batchRules(core)) { request ->
            val directory = directory()
            val member = signedIn(directory)
            val teamId = member.teamId ?: throw IllegalStateException("User must have team specified in order to book facilities.")

            val failures = mutableListOf<ProblemError>()
            val slots = mutableListOf<NewSlot>()
            for ((i, slot) in request.slots.withIndex()) {
                val facility = directory.facilities.singleOrNull { it.name == slot.facilityName }?.takeIf { it.isBookable }
                when {
                    facility == null -> failures += ProblemError("slots[$i]", "${slot.facilityName} does not exist", "EX12")
                    !facility.isBookableBy(teamId) -> failures += ProblemError("slots[$i]", "You do not have permission to book ${facility.name}", "EX13")
                    else -> slots += NewSlot(facility.id, slot.startDateTime.toInstant(), slot.endDateTime.toInstant())
                }
            }
            if (failures.isNotEmpty()) throw Invalid(failures)

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            if (!details.fits()) throw Invalid(listOf(ProblemError("description", "Event information is too long.", "EX14")))

            val result = bookings.create(directory.tenant.id, member, details, slots)
            if (!result.succeeded) {
                throw Invalid(
                    result.conflicts.map {
                        if (it.withBookingId != null) {
                            ProblemError("slots[${it.index}]", "Overlaps with booking ${it.withBookingId}", "EX10")
                        } else {
                            ProblemError("slots[${it.index}]", "Overlaps with slot ${it.withEarlierIndex!! + 1} in this batch", "EX11")
                        }
                    },
                )
            }

            call.respond(result.created.map(directory::booking))
        }.responds<List<PhoneBooking>>()

        postJson<BookingPutRequest>("/booking/{id}", updateRules) { request ->
            val directory = directory()
            val member = signedIn(directory)
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@postJson call.respond(HttpStatusCode.NotFound)
            if (!member.isInTeamOf(directory.currentMember(booking.bookedByMemberId))) throw forbidden("You can only update bookings made by your team.")

            val start = request.startDateTime?.toInstant()
            val end = request.endDateTime?.toInstant()
            if (BookingRules.timeChanged(booking, start, end)) {
                validateTimeChange(booking, start!!, end!!, core.clock.instant())
            }

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            if (!details.fits()) throw Invalid(listOf(ProblemError("description", "Event information is too long.")))

            val result = bookings.update(directory.tenant.id, member, booking.id, details, start, end)
            if (result.notFound) return@postJson call.respond(HttpStatusCode.NotFound)
            val saved = result.updated ?: throw Invalid(listOf(ProblemError("endDateTime", "Overlaps with booking ${result.clashesWith}")))

            call.response.header(HttpHeaders.Location, call.locationOf(saved))
            call.respond(HttpStatusCode.Created, directory.booking(saved))
        }.refuses(HttpStatusCode.Forbidden, "It is not a booking of their team").responds<PhoneBooking>(HttpStatusCode.Created)

        delete("/booking/{id}") {
            val directory = directory()
            val member = signedIn(directory)
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@delete call.respond(HttpStatusCode.NotFound)

            // Anyone in the same team can cancel each other's bookings. Admins can cancel any booking.
            if (!BookingRules.canManage(member, directory.currentMember(booking.bookedByMemberId))) throw forbidden("You can only cancel bookings made by your team.")

            bookings.cancel(directory.tenant.id, member, booking.id)
            call.respond(HttpStatusCode.NoContent)
        }.refuses(HttpStatusCode.Forbidden, "It is not a booking of their team")

        get("/admin/bookings") {
            val directory = directory()
            signedInAdmin(directory, "You do not have permission to access admin bookings.")

            call.respond(bookings.listAll(directory.tenant.id, null, null).sortedByDescending { it.startsAt }.map(directory::bookingWithUser))
        }

        get("/admin/bookings/{id}") {
            val directory = directory()
            signedInAdmin(directory, "You do not have permission to access this booking.")

            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respond(directory.bookingWithUser(booking))
        }

        putJson<BookingPutRequest>("/admin/bookings/{id}") { request ->
            val directory = directory()
            val admin = signedInAdmin(directory, "You do not have permission to edit bookings.")
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: throw IllegalStateException("Booking does not exist.")

            val details = BookingDetails(request.title ?: "", request.description, request.contactName, request.contactPhone)
            val saved = bookings.update(directory.tenant.id, admin, booking.id, details, null, null).updated ?: throw NoSuchElementException("Booking ${booking.id} does not exist.")
            call.respond(directory.booking(saved))
        }.responds<PhoneBooking>().named("AdminBookingsPutEndpoint")

        delete("/admin/bookings/{id}") {
            val directory = directory()
            val admin = signedInAdmin(directory, "You do not have permission to delete bookings.")
            val booking = activeBooking(directory.tenant.id, call.uuid("id")) ?: throw IllegalStateException("Booking does not exist.")

            bookings.cancel(directory.tenant.id, admin, booking.id)
            call.respond(HttpStatusCode.NoContent)
        }.named("AdminBookingsDeleteEndpoint")
    }.needsSignIn()
}

/** Whether somebody can book something that is for nobody: no, and a facility like that does not exist to a booking. */
private val Facility.isBookable: Boolean get() = isAvailableToAll || teamIds.isNotEmpty()

/** Whether this is who made the booking, or in their team. */
private fun Member.isInTeamOf(bookedBy: Member?): Boolean = id == bookedBy?.id || (teamId != null && teamId == bookedBy?.teamId)

private fun forbidden(reason: String) = Invalid(listOf(ProblemError(GENERAL_ERRORS, reason)), status = 403)

/** Where to get the booking: the same host the request came to. */
private fun ApplicationCall.locationOf(booking: Booking): String {
    val host = request.headers[HttpHeaders.Host] ?: "${request.local.serverHost}:${request.local.serverPort}"
    return "${request.local.scheme}://$host/booking/${booking.id}"
}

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
    val failures = mutableListOf<ProblemError>()
    if (booking.endsAt <= now) {
        failures += ProblemError("startDateTime", "This booking is over, so its time can no longer be changed")
    } else {
        if (start != booking.startsAt && start < now) {
            failures += ProblemError(
                "startDateTime",
                if (booking.startsAt <= now) "This booking has started, so only its end time can be changed" else "Start Date Time must be in the future",
            )
        }
        if (end <= now) failures += ProblemError("endDateTime", "End time must be in the future")
    }
    if (failures.isNotEmpty()) throw Invalid(failures)
}

/** What a time of a new booking has to be: in the future, with the end after the start, and on the half hour. */
private fun Problems.timeRules(core: CoreServices, prefix: String, start: OffsetDateTime, end: OffsetDateTime) {
    check(start.toInstant() >= core.clock.instant(), "${prefix}startDateTime", "Start Date Time must be in the future")
    check(end.toInstant() > start.toInstant(), "${prefix}endDateTime", "End time must be after start time")
    check(start.minute % 30 == 0, "${prefix}startDateTime", "Duration must be in 30 minute intervals")
    check(end.minute % 30 == 0, "${prefix}endDateTime", "Duration must be in 30 minute intervals")
}

private fun postRules(core: CoreServices): Rules<PostRequest> = {
    timeRules(core, "", it.startDateTime, it.endDateTime)
    notBlank("title", it.title)
    maxLength("title", it.title, TITLE_LENGTH)
}

private fun batchRules(core: CoreServices): Rules<BookingPostRequest<BookingSlot>> = {
    notBlank("title", it.title)
    maxLength("title", it.title, TITLE_LENGTH)
    check(it.slots.isNotEmpty(), "slots", "Select at least one time slot")
    check(it.slots.size <= MAX_SLOTS, "slots", "A batch can have at most $MAX_SLOTS bookings")
    it.slots.forEachIndexed { i, slot ->
        notBlank("slots[$i].facilityName", slot.facilityName)
        timeRules(core, "slots[$i].", slot.startDateTime, slot.endDateTime)
    }
}

private val updateRules: Rules<BookingPutRequest> = {
    notBlank("title", it.title)
    maxLength("title", it.title, TITLE_LENGTH)
    val start = it.startDateTime
    val end = it.endDateTime
    check(start == null || end != null, "endDateTime", "End time is required when changing the time slot")
    check(end == null || start != null, "startDateTime", "Start time is required when changing the time slot")
    if (start != null && end != null) {
        check(end.toInstant() > start.toInstant(), "endDateTime", "End time must be after start time")
        check(start.minute % 30 == 0, "startDateTime", "Duration must be in 30 minute intervals")
        check(end.minute % 30 == 0, "endDateTime", "Duration must be in 30 minute intervals")
    }
}
