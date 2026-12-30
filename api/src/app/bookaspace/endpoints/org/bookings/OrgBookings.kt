@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.endpoints.org.bookings

import app.bookaspace.bookings.CONTACT_NAME_LENGTH
import app.bookaspace.bookings.CONTACT_PHONE_LENGTH
import app.bookaspace.bookings.DESCRIPTION_LENGTH
import app.bookaspace.bookings.MAX_SLOTS
import app.bookaspace.bookings.TITLE_LENGTH
import app.bookaspace.bookings.NO_TIME
import app.bookaspace.endpoints.BookingPostRequest
import app.bookaspace.endpoints.BookingPutRequest
import app.bookaspace.http.Problems
import app.bookaspace.http.Rules
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import io.ktor.openapi.JsonSchema
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@JsonSchema.Title("OrgBookingsPostSlot")
class Slot(val facilityId: UUID = UUID(0, 0), val startDateTime: OffsetDateTime = NO_TIME, val endDateTime: OffsetDateTime = NO_TIME)

internal val bookingPostRules: Rules<BookingPostRequest<Slot>> = {
    bookingTextRules(it.title, it.description, it.contactName, it.contactPhone)
    check(it.slots.isNotEmpty(), "slots", "Select at least one time slot")
    check(it.slots.size <= MAX_SLOTS, "slots", "At most $MAX_SLOTS can be booked together")
}

internal val bookingPutRules: Rules<BookingPutRequest> = {
    bookingTextRules(it.title, it.description, it.contactName, it.contactPhone)
    check(it.startDateTime == null || it.endDateTime != null, "endDateTime", "The end is needed when changing the time.")
    check(it.endDateTime == null || it.startDateTime != null, "startDateTime", "The start is needed when changing the time.")
}

/** What the text of a booking has to be, which is the same for every endpoint that makes or changes one. */
internal fun Problems.bookingTextRules(title: String?, description: String?, contactName: String?, contactPhone: String?) {
    notBlank("title", title)
    maxLength("title", title, TITLE_LENGTH)
    maxLength("description", description, DESCRIPTION_LENGTH)
    maxLength("contactName", contactName, CONTACT_NAME_LENGTH)
    maxLength("contactPhone", contactPhone, CONTACT_PHONE_LENGTH)
}

