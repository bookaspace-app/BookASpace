@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.outbox

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * The outbox messages that bookings write, which are made where a booking is made (the LegacyBookings and OrgBookings slices) and handled elsewhere
 * (the Outbox and Calendar slices), so that what they hold is in one place, for both sides. They are read and written with `Payloads`
 * (the property names as they are in C#).
 */
@Serializable
enum class BookingChange {
    Created,
    Updated,
    Cancelled,
}

/**
 * The outbox message that tells people about a booking change (type [TYPE]). Bookings made together share one
 * message, so each person is told once for the batch.
 *
 * @property actorMemberId Who made, changed or cancelled the bookings.
 * @property previousStartUtc When a booking was moved, where it was, so nobody turns up at the old time.
 * @property delivered Who has been told already, kept when sending fails part way, so trying again doesn't tell them twice.
 */
@Serializable
class TelegramBookingPayload(
    var change: BookingChange = BookingChange.Created,
    var bookingIds: List<UUID> = emptyList(),
    var actorMemberId: UUID = UUID(0, 0),
    var previousStartUtc: Instant? = null,
    var previousEndUtc: Instant? = null,
    var delivered: List<UUID> = emptyList(),
) {
    companion object {
        /** The type of the outbox message. */
        const val TYPE = "telegram.booking"
    }
}

/** What the outbox message that says a booking's event in the calendar is out of date holds. */
@Serializable
class CalendarBookingPayload(
    var bookingId: UUID = UUID(0, 0),
    /** Send it even though what was sent last is the version it is now, to put back what was changed in the calendar. */
    var force: Boolean = false,
)

class CalendarOutbox(private val db: Database, private val writer: OutboxWriter) {
    /**
     * Says that the bookings' events in the tenant's calendar are out of date, if it has one that is
     * working. Call it in the same transaction as the change. It doesn't say what changed: what is sent is
     * what the booking is when it is sent, so messages that are retried, or overtaken, can't send old news.
     *
     * @return Whether there was a calendar to send them to.
     */
    suspend fun enqueue(tenantId: UUID, bookingIds: Iterable<UUID>): Boolean {
        val working = db.transaction {
            !CalendarConnections.selectAll().where { (CalendarConnections.tenantId eq tenantId) and (CalendarConnections.status eq CalendarConnectionStatus.Active) }.limit(1).empty()
        }
        if (!working) return false

        for (bookingId in bookingIds) {
            writer.enqueue(tenantId, MESSAGE_TYPE, CalendarBookingPayload(bookingId = bookingId))
        }

        return true
    }

    companion object {
        const val MESSAGE_TYPE = "calendar.booking"
    }
}
