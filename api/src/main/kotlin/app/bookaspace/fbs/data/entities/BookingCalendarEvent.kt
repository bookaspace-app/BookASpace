package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
import java.time.Instant
import java.util.UUID

/**
 * Which version of a booking its event in the calendar shows, so a booking that is already up to date is
 * not sent again, and one that was cancelled can have its event removed.
 */
data class BookingCalendarEvent(
    val bookingId: UUID,
    val tenantId: UUID,
    /** Which calendar it is in, so changing the tenant's calendar sends everything again. */
    val calendarId: String,
    /** What Google calls the event: the booking's ID without dashes, the same as before bookings were in the database. */
    val eventId: String,
    /** The [Booking.revision] the event shows. */
    val syncedRevision: Int,
    val syncedAt: Instant = Instant.now(),
)

object BookingCalendarEvents : Table<BookingCalendarEvent>("BookingCalendarEvent") {
    val bookingId = uuid("BookingId", BookingCalendarEvent::bookingId).primaryKey()
    val tenantId = uuid("TenantId", BookingCalendarEvent::tenantId)
    val calendarId = string("CalendarId", 256, BookingCalendarEvent::calendarId)
    val eventId = string("EventId", 64, BookingCalendarEvent::eventId)
    val syncedRevision = int("SyncedRevision", BookingCalendarEvent::syncedRevision)
    val syncedAt = instant("SyncedAt", get = BookingCalendarEvent::syncedAt)

    override fun read(row: Row) =
        BookingCalendarEvent(
            bookingId = row[bookingId],
            tenantId = row[tenantId],
            calendarId = row[calendarId],
            eventId = row[eventId],
            syncedRevision = row[syncedRevision],
            syncedAt = row[syncedAt],
        )
}
