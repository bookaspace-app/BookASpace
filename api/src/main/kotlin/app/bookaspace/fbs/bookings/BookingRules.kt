package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.TenantMember
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

/** Who can do what with bookings of an organisation, and when they can start and end. */
object BookingRules {
    /** Admins can book anything. Others can book what is available to all, and what their unit has been given. */
    fun canBook(member: TenantMember, facility: Facility, unitsWithAccess: Set<UUID>): Boolean =
        member.role == MemberRole.Admin || facility.availableToAll || (member.unitId?.let { it in unitsWithAccess } ?: false)

    /**
     * Whether the member can change or cancel a booking: their own, those of somebody in their unit, and any if they
     * are an admin.
     */
    fun canManage(member: TenantMember, bookedBy: TenantMember?): Boolean =
        member.role == MemberRole.Admin || bookedBy?.id == member.id || (member.unitId?.let { bookedBy?.unitId == it } ?: false)

    /**
     * Whether the time is on a slot, which is worked out in the organisation's time zone, not in whichever offset
     * it was sent in.
     */
    fun isOnSlot(time: OffsetDateTime, zone: ZoneId, slotMinutes: Int): Boolean {
        val local = time.atZoneSameInstant(zone).toLocalTime()
        // Ticks of 100 nanoseconds, as TimeOfDay.Ticks, so a time with a fraction is not on a slot
        val ticks = local.toNanoOfDay() / 100
        return ticks % (Duration.ofMinutes(slotMinutes.toLong()).toNanos() / 100) == 0L && local.toNanoOfDay() % 100 == 0L
    }
}
