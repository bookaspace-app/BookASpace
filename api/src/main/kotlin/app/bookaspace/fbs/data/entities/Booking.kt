package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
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

object Bookings : Table<Booking>("Booking") {
    val id = uuid("Id", Booking::id).primaryKey()
    val tenantId = uuid("TenantId", Booking::tenantId)
    val facilityId = uuid("FacilityId", Booking::facilityId)
    val startUtc = instant("StartUtc", get = Booking::startUtc)
    val endUtc = instant("EndUtc", get = Booking::endUtc)
    val conduct = string("Conduct", 200, Booking::conduct)
    val description = stringOrNull("Description", 2000, Booking::description)
    val pocName = stringOrNull("PocName", 200, Booking::pocName)
    val pocPhone = stringOrNull("PocPhone", 32, Booking::pocPhone)
    val bookedByMemberId = uuid("BookedByMemberId", Booking::bookedByMemberId)
    val updatedByMemberId = uuidOrNull("UpdatedByMemberId", Booking::updatedByMemberId)
    val unitId = uuidOrNull("UnitId", Booking::unitId)
    val batchId = uuidOrNull("BatchId", Booking::batchId)
    val revision = int("Revision", Booking::revision)
    val createdAt = instant("CreatedAt", get = Booking::createdAt)
    val updatedAt = instant("UpdatedAt", get = Booking::updatedAt)
    val cancelledAt = instantOrNull("CancelledAt", get = Booking::cancelledAt)
    val cancelledByMemberId = uuidOrNull("CancelledByMemberId", Booking::cancelledByMemberId)

    init {
        index("IX_Booking_TenantId_FacilityId_Start_End", tenantId, facilityId, startUtc, endUtc)
        index("IX_Booking_TenantId_StartUtc", tenantId, startUtc)
        index("IX_Booking_TenantId_BookedByMemberId_StartUtc", tenantId, bookedByMemberId, startUtc)
    }

    override fun read(row: Row) =
        Booking(
            id = row[id],
            tenantId = row[tenantId],
            facilityId = row[facilityId],
            startUtc = row[startUtc],
            endUtc = row[endUtc],
            conduct = row[conduct],
            description = row[description],
            pocName = row[pocName],
            pocPhone = row[pocPhone],
            bookedByMemberId = row[bookedByMemberId],
            updatedByMemberId = row[updatedByMemberId],
            unitId = row[unitId],
            batchId = row[batchId],
            revision = row[revision],
            createdAt = row[createdAt],
            updatedAt = row[updatedAt],
            cancelledAt = row[cancelledAt],
            cancelledByMemberId = row[cancelledByMemberId],
        )
}
