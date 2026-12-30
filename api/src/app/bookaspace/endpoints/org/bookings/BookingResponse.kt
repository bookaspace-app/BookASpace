@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.endpoints.org.bookings

import app.bookaspace.app.CoreServices
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingRules
import app.bookaspace.data.TenantTimeZone
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Member
import app.bookaspace.tenancy.TenantContext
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
    val title: String,
    val description: String?,
    /** The person to contact, as it was written when the booking was made or last changed. */
    val contactName: String?,
    val contactPhone: String?,
    /** Who made it, which never changes. */
    val bookedBy: Person,
    /** Who last changed it, if anyone has. */
    val updatedBy: Person?,
    /** Whether the caller can change or cancel it. */
    val canManage: Boolean,
)

@Serializable
class Person(val memberId: UUID, val displayName: String, val teamId: UUID? = null)

/** Bookings as the caller sees them: with the facility and people named, and times in the organisation's zone. */
suspend fun CoreServices.bookingResponses(context: TenantContext, rows: List<Booking>): List<BookingResponse> {
    val tenant = context.tenant
    val zone = TenantTimeZone.of(tenant)
    val facilities = repos.facilities.ofTenant(tenant.id).associateBy { it.id }
    // Including those who have left: what they booked is still theirs. Only those the bookings name, as an organisation can have hundreds and one booking has two
    val people = rows.flatMapTo(mutableSetOf()) { listOfNotNull(it.bookedByMemberId, it.updatedByMemberId) }
    val members = repos.members.findAll(tenant.id, people).associateBy { it.id }

    fun personOf(member: Member?): Person? = member?.let { Person(it.id, it.displayName, it.teamId) }

    return rows.map { row ->
        val bookedBy = members[row.bookedByMemberId]
        BookingResponse(
            id = row.id,
            facilityId = row.facilityId,
            facilityName = facilities[row.facilityId]?.name,
            startDateTime = row.startsAt.atZone(zone).toOffsetDateTime(),
            endDateTime = row.endsAt.atZone(zone).toOffsetDateTime(),
            title = row.title,
            description = row.description,
            contactName = row.contactName,
            contactPhone = row.contactPhone,
            bookedBy = personOf(bookedBy) ?: Person(row.bookedByMemberId, "Unknown"),
            updatedBy = personOf(row.updatedByMemberId?.let { members[it] }),
            canManage = BookingRules.canManage(context.member, bookedBy),
        )
    }
}
