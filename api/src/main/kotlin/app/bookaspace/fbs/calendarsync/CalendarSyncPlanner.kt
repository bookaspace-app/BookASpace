package app.bookaspace.fbs.calendarsync

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.legacy.BookingCalendarEvents
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.legacy.CalendarConnections
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.outbox.CalendarBookingPayload
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.OutboxWriter
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Works out which bookings' events in the calendar are out of date, from what was sent, and says so in
 * the outbox. It is how a calendar that has just been connected gets every booking, how one that was put
 * right after failing catches up, and how changes made in the calendar by hand are put back.
 */
object CalendarSyncPlanner {
    /**
     * Bookings that haven't ended yet, or ended within this long ago, are kept in step. Older ones are
     * history that nobody looks at in the calendar.
     */
    val historyKept: Duration = Duration.ofDays(7)

    /**
     * @param all Every booking, even those that show the version they are now, to put back what was changed by hand.
     * @return How many were found to be out of date, or 0 if the tenant has no calendar that is working.
     */
    suspend fun enqueueOutOfDate(db: Database, signal: OutboxSignal, tenantId: UUID, all: Boolean = false, clock: Clock = Clock.systemUTC()): Int {
        // An organisation that can't be used has nothing sent to its calendar, and catches up when it can be again
        if (!db.exists("SELECT 1 FROM Tenant WHERE Id = ? AND Status = ? LIMIT 1", tenantId, TenantStatus.Active)) {
            return 0
        }

        val connection =
            db.selectOne(CalendarConnections, "WHERE TenantId = ? AND Status = ?", tenantId, CalendarConnectionStatus.Active)
                ?: return 0

        val since = clock.instant() - historyKept
        val calendarId = connection.calendarId
        val bookings =
            db.query("SELECT Id, Revision FROM Booking WHERE TenantId = ? AND CancelledAt IS NULL AND EndUtc > ?", tenantId, since) { it.uuid("Id") to it.int("Revision") }
        val sent =
            db.select(BookingCalendarEvents, "WHERE TenantId = ? AND CalendarId = ?", tenantId, calendarId).associate { it.bookingId to it.syncedRevision }

        val outOfDate =
            bookings
                .filter { (id, revision) -> all || sent[id].let { it == null || it < revision } }
                .map { it.first }
                .toMutableList()
        val forced: Set<UUID> = if (all) outOfDate.toSet() else emptySet()

        // Events of bookings that were cancelled since, and are still there
        val sentIds = sent.keys.toList()
        val cancelled =
            if (sentIds.isEmpty()) {
                emptyList()
            } else {
                db.query("SELECT Id FROM Booking WHERE TenantId = ? AND CancelledAt IS NOT NULL AND Id IN (?)", tenantId, sentIds) { it.uuid("Id") }
            }
        outOfDate.addAll(cancelled)

        // One transaction, so the messages are all written or none, and asking again doesn't double them:
        // a message for a booking that is up to date does nothing
        val writer = OutboxWriter(db, clock)
        db.legacyTransaction {
            for (id in outOfDate) {
                writer.enqueue(tenantId, CalendarOutbox.MESSAGE_TYPE, CalendarBookingPayload(bookingId = id, force = id in forced))
            }
        }

        if (outOfDate.isNotEmpty()) {
            signal.notifyNew()
        }

        return outOfDate.size
    }
}
