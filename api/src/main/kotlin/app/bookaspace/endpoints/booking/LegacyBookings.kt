@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.endpoints.booking

import app.bookaspace.data.PhoneNumbers
import app.bookaspace.data.TenantTimeZone
import app.bookaspace.bookings.Booking
import app.bookaspace.facilities.Facility
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenants.Team
import app.bookaspace.tenants.Tenant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** `default(DateTimeOffset)`: what a time that a request did not have is. */
internal val NO_TIME: OffsetDateTime = OffsetDateTime.of(1, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)

/** The most bookings one batch can make. */
const val MAX_SLOTS = 50

/** A booking, as the phone number sign-in's endpoints show it: the facility by name, the booker by phone number, the times in the organisation's time zone. */
@Serializable
data class PhoneBooking(
    val startDateTime: OffsetDateTime? = null,
    val endDateTime: OffsetDateTime? = null,
    val title: String? = null,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    val facilityName: String? = null,
    val userPhone: String? = null,
    val id: UUID = UUID(0, 0),
)

@Serializable
class PhoneUser(
    val team: String? = null,
    val name: String? = null,
    val phone: String? = null,
    val telegramChatId: String? = null,
    val notificationGroup: String? = null,
    val isAdmin: Boolean = false,
)

@Serializable
class PhoneBookingWithUser(
    val id: UUID,
    val facilityName: String?,
    val title: String?,
    val description: String?,
    val contactName: String?,
    val contactPhone: String?,
    val startDateTime: OffsetDateTime?,
    val endDateTime: OffsetDateTime?,
    val user: PhoneUser?,
)

@Serializable
class PhoneFacility(val name: String, val category: String?, val scope: List<String>)

@Serializable
class PhoneTimeSlot(val startDateTime: OffsetDateTime, val endDateTime: OffsetDateTime, val booking: PhoneBookingWithUser?)

@Serializable
class BookingSlot(
    val facilityName: String? = null,
    val startDateTime: OffsetDateTime = NO_TIME,
    val endDateTime: OffsetDateTime = NO_TIME,
)

@Serializable
class PostRequest(
    val title: String? = null,
    val description: String? = null,
    val facilityName: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    val startDateTime: OffsetDateTime = NO_TIME,
    val endDateTime: OffsetDateTime = NO_TIME,
)

@Serializable
class BatchRequest(
    val title: String? = null,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    val slots: List<BookingSlot> = emptyList(),
)

@Serializable
class UpdateRequest(
    val title: String? = null,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    /** New start of the booking. Leave both times out to keep the current time slot. */
    val startDateTime: OffsetDateTime? = null,
    /** New end of the booking. Leave both times out to keep the current time slot. */
    val endDateTime: OffsetDateTime? = null,
)

/** What an admin changes about a booking. */
@Serializable
class AdminEditRequest(
    val title: String? = null,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
)

/**
 * The organisation that the phone number sign-in is for, with what is needed to show its bookings by name: [facilities], [members] and [teams]. It is read
 * once for a request.
 */
internal class PhoneDirectory(val tenant: Tenant, val facilities: List<Facility>, val members: List<Member>, teams: List<Team>) {
    val zone = TenantTimeZone.of(tenant)
    private val facilityNames = facilities.associate { it.id to it.name }
    private val teamNames = teams.associate { it.id to it.name }
    private val memberIds = members.associateBy { it.id }

    /** Those who have not left. Somebody who has is only known by their bookings. */
    private val current = members.filter { it.status != MemberStatus.Removed }
    private val currentByPhone = current.filter { it.phone != null }.associateBy { it.phone!! }

    /** The member with the phone number, who has not left: not being one is a server error, as it always was. */
    fun memberByPhone(phone: String?): Member =
        PhoneNumbers.toStored(phone)?.let { currentByPhone[it] } ?: throw IllegalStateException("'$phone' is not a member.")

    fun currentMember(id: UUID): Member? = memberIds[id]?.takeIf { it.status != MemberStatus.Removed }

    /** The phone number of whoever booked, who may have left since. */
    fun bookerPhone(booking: Booking): String? = PhoneNumbers.toApi(memberIds[booking.bookedByMemberId]?.phone)

    fun user(member: Member?): PhoneUser? =
        member?.let {
            PhoneUser(it.teamId?.let(teamNames::get), it.displayName, PhoneNumbers.toApi(it.phone), it.legacyTelegramChatId, it.notificationScope.toString(), it.isAdmin)
        }

    fun booking(booking: Booking): PhoneBooking =
        PhoneBooking(
            startDateTime = booking.startsAt.atZone(zone).toOffsetDateTime(),
            endDateTime = booking.endsAt.atZone(zone).toOffsetDateTime(),
            title = booking.title,
            description = booking.description,
            contactName = booking.contactName,
            contactPhone = booking.contactPhone,
            facilityName = facilityNames[booking.facilityId],
            userPhone = bookerPhone(booking),
            id = booking.id,
        )

    fun bookingWithUser(booking: Booking): PhoneBookingWithUser =
        PhoneBookingWithUser(
            id = booking.id,
            facilityName = facilityNames[booking.facilityId],
            title = booking.title,
            description = booking.description,
            contactName = booking.contactName,
            contactPhone = booking.contactPhone,
            startDateTime = booking.startsAt.atZone(zone).toOffsetDateTime(),
            endDateTime = booking.endsAt.atZone(zone).toOffsetDateTime(),
            user = user(memberIds[booking.bookedByMemberId]?.phone?.let(currentByPhone::get)),
        )

    fun facility(facility: Facility): PhoneFacility =
        PhoneFacility(facility.name, facility.category, if (facility.isAvailableToAll) listOf("All") else facility.teamIds.mapNotNull(teamNames::get).sorted())
}
