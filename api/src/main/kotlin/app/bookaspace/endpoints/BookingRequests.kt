@file:UseSerializers(OffsetDateTimeSerializer::class)

package app.bookaspace.endpoints

import app.bookaspace.json.OffsetDateTimeSerializer
import java.time.OffsetDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** What is changed about a booking: what it says, and when it is if both times are given. Anything else that comes with it is not read. */
@Serializable
class BookingPutRequest(
    val title: String? = null,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    /** The new start. Leave both times out to keep the time it has. */
    val startDateTime: OffsetDateTime? = null,
    /** The new end. Leave both times out to keep the time it has. */
    val endDateTime: OffsetDateTime? = null,
)

/** One or several bookings made together, all of them or none if any can't be, of slots of type [S]: what and when, written the way the endpoint names a facility. */
@Serializable
class BookingPostRequest<S>(
    val title: String? = null,
    val description: String? = null,
    /** Who to contact about the booking, as it is to be written on it. */
    val contactName: String? = null,
    val contactPhone: String? = null,
    val slots: List<S> = emptyList(),
)
