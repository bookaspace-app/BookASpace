@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.fbs.dtos

import app.bookaspace.fbs.entities.User
import app.bookaspace.fbs.json.OffsetDateTimeSerializer
import app.bookaspace.fbs.json.UuidSerializer
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@SerialName("Fbs.WebApi.Dtos.BookingSlot")
class BookingSlot(
    var facilityName: String? = null,
    var startDateTime: OffsetDateTime = OffsetDateTime.MIN,
    var endDateTime: OffsetDateTime = OffsetDateTime.MIN,
)

@Serializable
@SerialName("Fbs.WebApi.Dtos.BookingWithUser")
class BookingWithUser(
    var id: UUID = UUID(0, 0),
    var facilityName: String? = null,
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var startDateTime: OffsetDateTime? = null,
    var endDateTime: OffsetDateTime? = null,
    var user: User? = null,
)

@Serializable
@SerialName("Fbs.WebApi.Dtos.Facility")
class Facility(
    var name: String? = null,
    var group: String? = null,
    var scope: List<String>? = null,
)

@Serializable
@SerialName("Fbs.WebApi.Dtos.TimeSlot")
class TimeSlot(
    var startDateTime: OffsetDateTime = OffsetDateTime.MIN,
    var endDateTime: OffsetDateTime = OffsetDateTime.MIN,
    var booking: BookingWithUser? = null,
)
