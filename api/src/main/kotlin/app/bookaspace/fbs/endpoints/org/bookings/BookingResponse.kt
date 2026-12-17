@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.fbs.endpoints.org.bookings

import app.bookaspace.fbs.bookings.BookingRules
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.TenantTimeZone
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.legacy.Facilities
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.json.OffsetDateTimeSerializer
import app.bookaspace.fbs.json.UuidSerializer
import app.bookaspace.fbs.tenancy.LegacyTenantContext
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class BookingResponse(
    val id: UUID,
    val facilityId: UUID,
    val facilityName: String?,
    /** In the organisation's time zone. */
    val startDateTime: OffsetDateTime,
    val endDateTime: OffsetDateTime,
    val conduct: String,
    val description: String?,
    /** The point of contact, as it was written when the booking was made or last changed. */
    val pocName: String?,
    val pocPhone: String?,
    /** Who made it, which never changes. */
    val bookedBy: Person,
    /** Who last changed it, if anyone has. */
    val updatedBy: Person?,
    /** Whether the caller can change or cancel it. */
    val canManage: Boolean,
)

@Serializable
class Person(val memberId: UUID, val displayName: String, val unitId: UUID? = null)

object BookingViews {
    /** Bookings as the caller sees them: with the facility and people named, and times in the organisation's zone. */
    suspend fun toResponses(db: Database, context: LegacyTenantContext, rows: List<Booking>): List<BookingResponse> {
        val tenant = context.tenant
        val tenantId = tenant.id
        val zone = TenantTimeZone.of(tenant)
        val facilities = db.select(Facilities, "WHERE TenantId = ?", tenantId).associateBy { it.id }
        // Including those who have left: what they booked is still theirs
        val members = db.select(TenantMembers, "WHERE TenantId = ?", tenantId).associateBy { it.id }

        fun personOf(id: UUID?): Person? = id?.let { members[it] }?.let { Person(it.id, it.displayName, it.unitId) }

        return rows.map { row ->
            val bookedBy = members[row.bookedByMemberId]
            BookingResponse(
                id = row.id,
                facilityId = row.facilityId,
                facilityName = facilities[row.facilityId]?.name,
                startDateTime = row.startUtc.atZone(zone).toOffsetDateTime(),
                endDateTime = row.endUtc.atZone(zone).toOffsetDateTime(),
                conduct = row.conduct,
                description = row.description,
                pocName = row.pocName,
                pocPhone = row.pocPhone,
                bookedBy = personOf(row.bookedByMemberId) ?: Person(row.bookedByMemberId, "Unknown"),
                updatedBy = personOf(row.updatedByMemberId),
                canManage = BookingRules.canManage(context.member, bookedBy),
            )
        }
    }
}
