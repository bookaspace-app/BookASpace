package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID

data class Booking(
    val id: UUID,
    val tenantId: UUID,
    val facilityId: UUID,
    val startUtc: Instant,
    val endUtc: Instant,
    val conduct: String,
    val description: String? = null,
    /** The point of contact's name, copied onto the booking when it was made. It is not looked up again. */
    val pocName: String? = null,
    val pocPhone: String? = null,
    /** Who made the booking. Never changes. */
    val bookedByMemberId: UUID,
    /** Who last changed it, if anyone has. */
    val updatedByMemberId: UUID? = null,
    /** The booker's unit when it was made, so it stays with the booking if they move. */
    val unitId: UUID? = null,
    /** Set on every booking made together, so they are told about as one. */
    val batchId: UUID? = null,
    /** Goes up with every change, so anything that follows the booking can tell it is out of date. */
    val revision: Int = 1,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    /** Cancelled bookings are kept, but no longer stop the facility being booked. */
    val cancelledAt: Instant? = null,
    val cancelledByMemberId: UUID? = null,
)
