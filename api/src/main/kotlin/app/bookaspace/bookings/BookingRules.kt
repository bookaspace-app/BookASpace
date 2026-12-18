package app.bookaspace.bookings

import app.bookaspace.facilities.Facility
import app.bookaspace.members.Member
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The most bookings one request can make together. */
const val MAX_SLOTS = 50

/** The most each text of a booking holds. */
const val TITLE_LENGTH = 100
const val DESCRIPTION_LENGTH = 2000
const val CONTACT_NAME_LENGTH = 200
const val CONTACT_PHONE_LENGTH = 32

/** What a time that a request did not have is: the start of the year 1, which no rule lets through. */
val NO_TIME: OffsetDateTime = OffsetDateTime.of(1, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

/** Who can do what with bookings of an organisation, and when they can start and end. */
object BookingRules {
    /** Admins can book anything. Others can book what is available to all, and what their team has been given. */
    fun canBook(member: Member, facility: Facility): Boolean = member.isAdmin || facility.isBookableBy(member.teamId)

    /**
     * Whether the member can change or cancel a booking: their own, those of somebody in their team, and any if they
     * are an admin.
     */
    fun canManage(member: Member, bookedBy: Member?): Boolean =
        member.isAdmin || bookedBy?.id == member.id || (member.teamId?.let { bookedBy?.teamId == it } ?: false)

    /**
     * Whether the time is on a slot, which is worked out in the organisation's time zone, not in whichever offset
     * it was sent in.
     */
    fun isOnSlot(time: OffsetDateTime, zone: ZoneId, slotMinutes: Int): Boolean {
        val local = time.atZoneSameInstant(zone).toLocalTime()
        // Ticks of 100 nanoseconds, so a time with a finer fraction is not on a slot
        val ticks = local.toNanoOfDay() / 100
        return ticks % (Duration.ofMinutes(slotMinutes.toLong()).toNanos() / 100) == 0L && local.toNanoOfDay() % 100 == 0L
    }

    /** Whether a new time, with either part left out for no change, is not the time the booking has. */
    fun timeChanged(booking: Booking, start: Instant?, end: Instant?): Boolean = (start ?: booking.startsAt) != booking.startsAt || (end ?: booking.endsAt) != booking.endsAt
}
