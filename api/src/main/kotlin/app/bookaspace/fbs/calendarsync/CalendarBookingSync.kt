package app.bookaspace.fbs.calendarsync

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.PhoneNumbers
import app.bookaspace.fbs.data.TenantTimeZone
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.BookingCalendarEvent
import app.bookaspace.fbs.data.entities.BookingCalendarEvents
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.json.Payloads
import app.bookaspace.fbs.outbox.CalendarBookingPayload
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.outbox.OutboxHandler
import app.bookaspace.fbs.outbox.OutboxPermanentFailureException
import app.bookaspace.fbs.telemetry.FbsMetrics
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID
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
    private val db: Database,
    private val calendar: GoogleCalendar,
    private val metrics: FbsMetrics,
    private val clock: Clock = Clock.systemUTC(),
) : OutboxHandler {
    private val log = LoggerFactory.getLogger(CalendarBookingSync::class.java)

    override val type: String get() = CalendarOutbox.MESSAGE_TYPE

    override suspend fun handle(message: OutboxMessage) {
        val payload = parse(message)
        val bookingId = payload.bookingId
        val tenantId = message.tenantId
        val connection = db.selectOne(CalendarConnections, "WHERE TenantId = ?", tenantId)
        if (connection == null || connection.status != CalendarConnectionStatus.Active) {
            // Turned off, or failed and not put right yet, which needs someone to
            return
        }

        val booking = db.selectOne(Bookings, "WHERE Id = ? AND TenantId = ?", bookingId, tenantId)
            ?: throw OutboxPermanentFailureException("Booking $bookingId does not exist.")

        val eventId = bookingId.toString().replace("-", "")
        val state = db.selectOne(BookingCalendarEvents, "WHERE BookingId = ?", bookingId)

        try {
            if (booking.cancelledAt != null) {
                // Even without a record of sending it: it may be one that was there before bookings were in the database
                delete(connection.calendarId, eventId)
                db.execute("DELETE FROM BookingCalendarEvent WHERE BookingId = ?", bookingId)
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
        val revision = booking.revision
        val latest = db.query("SELECT Revision FROM Booking WHERE Id = ?", bookingId) { it.int("Revision") }.firstOrNull()
            ?: throw IllegalStateException("Sequence contains no elements")
        if (latest != revision) {
            db.execute("DELETE FROM BookingCalendarEvent WHERE BookingId = ?", bookingId)
            throw IllegalStateException("Booking $bookingId changed while it was being sent, so it is sent again.")
        }

        record(connection, booking, eventId, revision)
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
        val tenant = checkNotNull(db.find(Tenants, booking.tenantId)) { "Sequence contains no elements" }
        val facility = db.find(Facilities, booking.facilityId)
        val bookedBy = db.find(TenantMembers, booking.bookedByMemberId)
        val unitId = booking.unitId ?: bookedBy?.unitId
        val unit = unitId?.let { db.find(Units, it)?.name }
        val zone = TenantTimeZone.of(tenant)

        return buildJsonObject {
            put("id", eventId)
            put("status", "confirmed")
            put("summary", "${unit ?: ""} ${booking.conduct}".trim())
            val location = if (facility?.group.isNullOrBlank()) facility?.name else "${facility.name} (${facility.group})"
            if (location != null) put("location", location)
            put("start", eventDateTime(booking.startUtc, zone, tenant.timeZone))
            put("end", eventDateTime(booking.endUtc, zone, tenant.timeZone))
            put(
                "description",
                listOf(
                    "Point of contact: ${booking.pocName ?: ""} / ${booking.pocPhone ?: ""}",
                    "",
                    "Booked by: ${unit ?: ""} / ${bookedBy?.displayName ?: ""}",
                    "Number: ${PhoneNumbers.toApi(bookedBy?.phone) ?: ""}",
                    "",
                    "Description:",
                    booking.description ?: "",
                ).joinToString("\n"),
            )
        }
    }

    private suspend fun record(connection: CalendarConnection, booking: Booking, eventId: String, revision: Int) {
        val bookingId = booking.id
        val calendarId = connection.calendarId
        val now = clock.instant()
        val updated =
            db.execute(
                // Never back to an older version, as another instance may have sent a newer one
                "UPDATE BookingCalendarEvent SET CalendarId = ?, EventId = ?, SyncedRevision = ?, SyncedAt = ? " +
                    "WHERE BookingId = ? AND (CalendarId <> ? OR SyncedRevision < ?)",
                calendarId,
                eventId,
                revision,
                now,
                bookingId,
                calendarId,
                revision,
            )

        if (updated == 0 && !db.exists("SELECT 1 FROM BookingCalendarEvent WHERE BookingId = ? LIMIT 1", bookingId)) {
            try {
                db.insert(
                    BookingCalendarEvents,
                    BookingCalendarEvent(
                        bookingId = bookingId,
                        tenantId = booking.tenantId,
                        calendarId = calendarId,
                        eventId = eventId,
                        syncedRevision = revision,
                        syncedAt = now,
                    ),
                )
            } catch (e: Exception) {
                // Another instance recorded it first, and what it recorded is at least as new
                if (!e.isDuplicate()) throw e
            }
        }
    }

    private suspend fun markFailed(connection: CalendarConnection, e: GoogleApiException) {
        var error = "${e.statusCode} ${e.message}"
        if (error.length > 1000) error = error.substring(0, 1000)
        val stopped =
            db.execute(
                "UPDATE CalendarConnection SET Status = ?, LastError = ? WHERE Id = ? AND Status = ?",
                CalendarConnectionStatus.Failed,
                error,
                connection.id,
                CalendarConnectionStatus.Active,
            )
        if (stopped > 0) {
            metrics.calendarsFailed.add(1)
        }

        log.error("Google Calendar refused tenant ${connection.tenantId}'s calendar, so it is no longer sent to", e)
    }

    private fun parse(message: OutboxMessage): CalendarBookingPayload =
        try {
            Payloads.decode<CalendarBookingPayload?>(message.payload) ?: throw OutboxPermanentFailureException("The message is empty.")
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
