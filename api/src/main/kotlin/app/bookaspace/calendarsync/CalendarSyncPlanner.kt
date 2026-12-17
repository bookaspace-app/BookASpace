package app.bookaspace.calendarsync

import app.bookaspace.data.Repositories
import app.bookaspace.outbox.CalendarBookingPayload
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.tenants.CalendarConnectionStatus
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
    suspend fun enqueueOutOfDate(repos: Repositories, signal: OutboxSignal, tenantId: UUID, all: Boolean = false, clock: Clock = Clock.systemUTC()): Int {
        // An organisation that can't be used has nothing sent to its calendar, and catches up when it can be again
        if (repos.tenants.find(tenantId)?.isActive != true) {
            return 0
        }

        val connection = repos.tenants.calendarConnection(tenantId)?.takeIf { it.status == CalendarConnectionStatus.Active } ?: return 0

        val bookings = repos.bookings.revisionsEndingAfter(tenantId, clock.instant() - historyKept)
        val sent = repos.bookings.syncedRevisions(tenantId, connection.calendarId)

        val outOfDate =
            bookings
                .filter { (id, revision) -> all || sent[id].let { it == null || it < revision } }
                .keys
                .toMutableList()
        val forced: Set<UUID> = if (all) outOfDate.toSet() else emptySet()

        // Events of bookings that were cancelled since, and are still there
        outOfDate.addAll(repos.bookings.cancelledAmong(tenantId, sent.keys))

        // One transaction, so the messages are all written or none, and asking again doesn't double them:
        // a message for a booking that is up to date does nothing
        val writer = OutboxWriter(repos.db, clock)
        repos.db.transaction {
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
