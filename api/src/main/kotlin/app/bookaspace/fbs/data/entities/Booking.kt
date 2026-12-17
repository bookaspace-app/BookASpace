package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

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

object Bookings : Table("Booking") {
    val id = uuidText("Id")
    val tenantId = uuidText("TenantId")
    val facilityId = uuidText("FacilityId")
    val startUtc = instant("StartUtc")
    val endUtc = instant("EndUtc")
    val conduct = varchar("Conduct", 200)
    val description = varchar("Description", 2000).nullable()
    val pocName = varchar("PocName", 200).nullable()
    val pocPhone = varchar("PocPhone", 32).nullable()
    val bookedByMemberId = uuidText("BookedByMemberId")
    val updatedByMemberId = uuidText("UpdatedByMemberId").nullable()
    val unitId = uuidText("UnitId").nullable()
    val batchId = uuidText("BatchId").nullable()
    val revision = integer("Revision")
    val createdAt = instant("CreatedAt")
    val updatedAt = instant("UpdatedAt")
    val cancelledAt = instant("CancelledAt").nullable()
    val cancelledByMemberId = uuidText("CancelledByMemberId").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("IX_Booking_TenantId_FacilityId_Start_End", false, tenantId, facilityId, startUtc, endUtc)
        index("IX_Booking_TenantId_StartUtc", false, tenantId, startUtc)
        index("IX_Booking_TenantId_BookedByMemberId_StartUtc", false, tenantId, bookedByMemberId, startUtc)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: Booking) {
        this[Bookings.id] = e.id
        this[Bookings.tenantId] = e.tenantId
        this[Bookings.facilityId] = e.facilityId
        this[Bookings.startUtc] = e.startUtc
        this[Bookings.endUtc] = e.endUtc
        this[Bookings.conduct] = e.conduct
        this[Bookings.description] = e.description
        this[Bookings.pocName] = e.pocName
        this[Bookings.pocPhone] = e.pocPhone
        this[Bookings.bookedByMemberId] = e.bookedByMemberId
        this[Bookings.updatedByMemberId] = e.updatedByMemberId
        this[Bookings.unitId] = e.unitId
        this[Bookings.batchId] = e.batchId
        this[Bookings.revision] = e.revision
        this[Bookings.createdAt] = e.createdAt
        this[Bookings.updatedAt] = e.updatedAt
        this[Bookings.cancelledAt] = e.cancelledAt
        this[Bookings.cancelledByMemberId] = e.cancelledByMemberId
    }

    fun insert(e: Booking) = insert { it.from(e) }
}

fun ResultRow.toBooking() =
    Booking(
        id = this[Bookings.id],
        tenantId = this[Bookings.tenantId],
        facilityId = this[Bookings.facilityId],
        startUtc = this[Bookings.startUtc],
        endUtc = this[Bookings.endUtc],
        conduct = this[Bookings.conduct],
        description = this[Bookings.description],
        pocName = this[Bookings.pocName],
        pocPhone = this[Bookings.pocPhone],
        bookedByMemberId = this[Bookings.bookedByMemberId],
        updatedByMemberId = this[Bookings.updatedByMemberId],
        unitId = this[Bookings.unitId],
        batchId = this[Bookings.batchId],
        revision = this[Bookings.revision],
        createdAt = this[Bookings.createdAt],
        updatedAt = this[Bookings.updatedAt],
        cancelledAt = this[Bookings.cancelledAt],
        cancelledByMemberId = this[Bookings.cancelledByMemberId],
    )
