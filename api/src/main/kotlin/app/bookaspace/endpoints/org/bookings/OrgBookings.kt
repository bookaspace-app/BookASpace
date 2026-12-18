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
import app.bookaspace.http.validator
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
class Slot(val facilityId: UUID = UUID(0, 0), val startDateTime: OffsetDateTime = NO_TIME, val endDateTime: OffsetDateTime = NO_TIME)

internal val bookingPostValidator =
    validator<BookingPostRequest<Slot>> {
        ruleFor(BookingPostRequest<Slot>::title) { notEmpty().maximumLength(TITLE_LENGTH) }
        ruleFor(BookingPostRequest<Slot>::description) { maximumLength(DESCRIPTION_LENGTH) }
        ruleFor(BookingPostRequest<Slot>::contactName) { maximumLength(CONTACT_NAME_LENGTH) }
        ruleFor(BookingPostRequest<Slot>::contactPhone) { maximumLength(CONTACT_PHONE_LENGTH) }
        ruleFor(BookingPostRequest<Slot>::slots) { notEmpty().withMessage("Select at least one time slot").must { it.size <= MAX_SLOTS }.withMessage("At most $MAX_SLOTS can be booked together") }
    }

internal val bookingPutValidator =
    validator<BookingPutRequest> {
        ruleFor(BookingPutRequest::title) { notEmpty().maximumLength(TITLE_LENGTH) }
        ruleFor(BookingPutRequest::description) { maximumLength(DESCRIPTION_LENGTH) }
        ruleFor(BookingPutRequest::contactName) { maximumLength(CONTACT_NAME_LENGTH) }
        ruleFor(BookingPutRequest::contactPhone) { maximumLength(CONTACT_PHONE_LENGTH) }
        ruleFor(BookingPutRequest::endDateTime) { notNull().whenever { it.startDateTime != null }.withMessage("The end is needed when changing the time.") }
        ruleFor(BookingPutRequest::startDateTime) { notNull().whenever { it.endDateTime != null }.withMessage("The start is needed when changing the time.") }
    }

