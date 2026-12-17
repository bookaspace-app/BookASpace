package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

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

object BookingCalendarEvents : Table("BookingCalendarEvent") {
    val bookingId = uuidText("BookingId")
    val tenantId = uuidText("TenantId")
    val calendarId = varchar("CalendarId", 256)
    val eventId = varchar("EventId", 64)
    val syncedRevision = integer("SyncedRevision")
    val syncedAt = instant("SyncedAt")

    override val primaryKey = PrimaryKey(bookingId)

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: BookingCalendarEvent) {
        this[BookingCalendarEvents.bookingId] = e.bookingId
        this[BookingCalendarEvents.tenantId] = e.tenantId
        this[BookingCalendarEvents.calendarId] = e.calendarId
        this[BookingCalendarEvents.eventId] = e.eventId
        this[BookingCalendarEvents.syncedRevision] = e.syncedRevision
        this[BookingCalendarEvents.syncedAt] = e.syncedAt
    }

    fun insert(e: BookingCalendarEvent) = insert { it.from(e) }
}

fun ResultRow.toBookingCalendarEvent() =
    BookingCalendarEvent(
        bookingId = this[BookingCalendarEvents.bookingId],
        tenantId = this[BookingCalendarEvents.tenantId],
        calendarId = this[BookingCalendarEvents.calendarId],
        eventId = this[BookingCalendarEvents.eventId],
        syncedRevision = this[BookingCalendarEvents.syncedRevision],
        syncedAt = this[BookingCalendarEvents.syncedAt],
    )
