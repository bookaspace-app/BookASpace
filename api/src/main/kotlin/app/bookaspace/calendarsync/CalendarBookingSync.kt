package app.bookaspace.calendarsync

import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingCalendarEvent
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.data.Repositories
import app.bookaspace.json.Payloads
import app.bookaspace.outbox.CalendarBookingPayload
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxHandler
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxPermanentFailureException
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.CalendarConnectionStatus
import java.time.Clock
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

/**
 * Copies a booking to the tenant's Google Calendar: adds its event, changes it, or removes it once the
 * booking is cancelled.
 *
 * The event is the booking as it is now, not as it was when the message was written, so a retry or a
 * message handled out of order still writes the current booking. The event's ID is the booking's ID without
 * dashes, the same ID used when bookings were kept in the calendar, so an event already there is updated
 * and not inserted again.
 *
 * Nothing is read back: changes made to the event in the calendar are replaced by the next change to the
 * booking, or by [CalendarSyncPlanner].
 */
class CalendarBookingSync(
    private val repos: Repositories,
    private val calendar: GoogleCalendar,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock = Clock.systemUTC(),
) : OutboxHandler {
    private val log = LoggerFactory.getLogger(CalendarBookingSync::class.java)

    override val type: String get() = CalendarOutbox.MESSAGE_TYPE

    override suspend fun handle(message: OutboxMessage) {
        val payload = parse(message)
        val bookingId = payload.bookingId
        val tenantId = message.tenantId
        val connection = repos.tenants.calendarConnection(tenantId)
        if (connection == null || connection.status != CalendarConnectionStatus.Active) {
            // Turned off, or failed and not put right yet, which needs someone to
            return
        }

        val booking = repos.bookings.find(tenantId, bookingId) ?: throw OutboxPermanentFailureException("Booking $bookingId does not exist.")

        val eventId = bookingId.toString().replace("-", "")
        val state = repos.bookings.calendarEvent(bookingId)

        try {
            if (booking.isCancelled) {
                // Even without a record of sending it: it may be one that was there before bookings were in the database
                delete(connection.calendarId, eventId)
                repos.bookings.deleteCalendarEvent(bookingId)
                return
            }

            if (!payload.force && state != null && state.calendarId == connection.calendarId && state.syncedRevision >= booking.revision) {
                return
            }

            upsert(connection, booking, eventId)
        } catch (e: GoogleApiException) {
            if (!e.isPermanent) throw e
            markFailed(connection, e)
            throw OutboxPermanentFailureException("Google Calendar refused: ${e.message}", e)
        }

        // If it changed again while it was being sent, what is in the calendar may be older than what another
        // instance sent. Forget what was sent, so that the message for the change sends it again
        val latest = checkNotNull(repos.bookings.currentRevision(bookingId))
        if (latest != booking.revision) {
            repos.bookings.deleteCalendarEvent(bookingId)
            throw IllegalStateException("Booking $bookingId changed while it was being sent, so it is sent again.")
        }

        repos.bookings.recordCalendarEvent(BookingCalendarEvent(bookingId, connection.calendarId, eventId, booking.revision, clock.instant()))
    }

    private suspend fun upsert(connection: CalendarConnection, booking: Booking, eventId: String) {
        val body = buildEvent(booking, eventId)
        val calendarId = connection.calendarId

        try {
            calendar.update(calendarId, eventId, body)
            return
        } catch (e: GoogleApiException) {
            if (!e.isNotFoundOrGone) throw e
        }

        try {
            calendar.insert(calendarId, body)
        } catch (e: GoogleApiException) {
            if (!e.isConflict) throw e
            // The ID is taken by an event that was removed, which is brought back by saying it is confirmed
            log.info("Event {} already exists in the calendar, updating it instead", eventId)
            calendar.update(calendarId, eventId, body)
        }
    }

    private suspend fun delete(calendarId: String, eventId: String) {
        try {
            calendar.delete(calendarId, eventId)
        } catch (e: GoogleApiException) {
            if (!e.isNotFoundOrGone) throw e
        }
    }

    private suspend fun buildEvent(booking: Booking, eventId: String): JsonObject {
        val tenant = checkNotNull(repos.tenants.find(booking.tenantId))
        val facility = repos.facilities.find(booking.tenantId, booking.facilityId)
        val bookedBy = repos.members.find(booking.tenantId, booking.bookedByMemberId)
        val teamId = booking.teamId ?: bookedBy?.teamId
        val team = teamId?.let { id -> repos.tenants.findTeam(booking.tenantId, id)?.name }
        val zone = zoneOf(tenant.timeZone)

        return buildJsonObject {
            put("id", eventId)
            put("status", "confirmed")
            put("summary", "${team ?: ""} ${booking.title}".trim())
            val location = if (facility?.category.isNullOrBlank()) facility?.name else "${facility.name} (${facility.category})"
            if (location != null) put("location", location)
            put("start", eventDateTime(booking.startsAt, zone, tenant.timeZone))
            put("end", eventDateTime(booking.endsAt, zone, tenant.timeZone))
            put(
                "description",
                listOf(
                    "Contact: ${booking.contactName ?: ""} / ${booking.contactPhone ?: ""}",
                    "",
                    "Booked by: ${team ?: ""} / ${bookedBy?.displayName ?: ""}",
                    "Number: ${PhoneNumbers.toApi(bookedBy?.phone) ?: ""}",
                    "",
                    "Description:",
                    booking.description ?: "",
                ).joinToString("\n"),
            )
        }
    }

    /** The organisation's time zone, or UTC when the host doesn't know it (a minimal image with no zone data), which still shows the right moments. */
    private fun zoneOf(name: String): ZoneId =
        try {
            ZoneId.of(name)
        } catch (_: DateTimeException) {
            ZoneOffset.UTC
        }

    private suspend fun markFailed(connection: CalendarConnection, e: GoogleApiException) {
        val error = "${e.statusCode} ${e.message}".take(1000)
        if (repos.tenants.failCalendarConnection(connection.tenantId, error)) {
            metrics.calendarsFailed.add(1)
        }

        log.error("Google Calendar refused tenant ${connection.tenantId}'s calendar, so it is no longer sent to", e)
    }

    private fun parse(message: OutboxMessage): CalendarBookingPayload =
        try {
            Payloads.decode<CalendarBookingPayload?>(message.payloadText) ?: throw OutboxPermanentFailureException("The message is empty.")
        } catch (e: SerializationException) {
            throw OutboxPermanentFailureException("The message could not be read.", e)
        } catch (e: IllegalArgumentException) {
            throw OutboxPermanentFailureException("The message could not be read.", e)
        }

    companion object {
        /** The start or end of an event: the moment as it is on the clocks of the tenant, and the zone's name. */
        fun eventDateTime(at: Instant, zone: ZoneId, zoneName: String): JsonObject =
            buildJsonObject {
                put("dateTime", rfc3339(at.atZone(zone).toOffsetDateTime()))
                put("timeZone", JsonPrimitive(zoneName))
            }

        /** A time as the Google client writes it: RFC 3339 with the offset, and milliseconds when there are any. */
        fun rfc3339(value: OffsetDateTime): String {
            val millis = value.nano / 1_000_000
            val fraction = if (millis == 0) "" else "." + millis.toString().padStart(3, '0').trimEnd('0')
            val local = value.toLocalDateTime().withNano(0).toString().let { if (it.length == 16) "$it:00" else it }
            val offset = value.offset.id.let { if (it == "Z") "+00:00" else it }
            return "$local$fraction$offset"
        }
    }
}
