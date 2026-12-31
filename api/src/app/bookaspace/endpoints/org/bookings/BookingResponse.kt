@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.endpoints.org.bookings

import app.bookaspace.bookings.NO_TIME
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.OffsetDateTime
import java.util.UUID

/** One slot to book: a facility, and when. */
@Serializable
class Slot(val facilityId: UUID = UUID(0, 0), val startDateTime: OffsetDateTime = NO_TIME, val endDateTime: OffsetDateTime = NO_TIME)

/** A booking as whoever is asking sees it. */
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
