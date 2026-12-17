package app.bookaspace.fbs.data.entities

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
