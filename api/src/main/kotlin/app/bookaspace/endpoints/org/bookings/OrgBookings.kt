@file:UseSerializers(UuidSerializer::class, OffsetDateTimeSerializer::class)

package app.bookaspace.endpoints.org.bookings

import app.bookaspace.http.validator
import app.bookaspace.json.OffsetDateTimeSerializer
import app.bookaspace.json.UuidSerializer
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

const val DEFAULT_DAYS = 31
const val MAX_DAYS = 93
const val MAX_BOOKINGS = 2000
const val MAX_SLOTS = 50

/** What a `DateTimeOffset` that was not sent is: the start of the year 1. */
private val DEFAULT_TIME: OffsetDateTime = OffsetDateTime.of(1, 1, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC)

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

@Serializable
class BookingPostRequest(
    val title: String? = null,
    val description: String? = null,
    /** Who to contact about the booking, as it is to be written on it. */
    val contactName: String? = null,
    val contactPhone: String? = null,
    /** What to book. More than one is booked together: all of them, or none if any can't be. */
    val slots: List<Slot> = emptyList(),
)

@Serializable
class Slot(val facilityId: UUID = UUID(0, 0), val startDateTime: OffsetDateTime = DEFAULT_TIME, val endDateTime: OffsetDateTime = DEFAULT_TIME)

internal val bookingPostValidator =
    validator<BookingPostRequest> {
        ruleFor(BookingPostRequest::title) { notEmpty().maximumLength(100) }
        ruleFor(BookingPostRequest::description) { maximumLength(2000) }
        ruleFor(BookingPostRequest::contactName) { maximumLength(200) }
        ruleFor(BookingPostRequest::contactPhone) { maximumLength(32) }
        ruleFor(BookingPostRequest::slots) { notEmpty().withMessage("Select at least one time slot").must { it.size <= MAX_SLOTS }.withMessage("At most $MAX_SLOTS can be booked together") }
    }

internal val bookingPutValidator =
    validator<BookingPutRequest> {
        ruleFor(BookingPutRequest::title) { notEmpty().maximumLength(100) }
        ruleFor(BookingPutRequest::description) { maximumLength(2000) }
        ruleFor(BookingPutRequest::contactName) { maximumLength(200) }
        ruleFor(BookingPutRequest::contactPhone) { maximumLength(32) }
        ruleFor(BookingPutRequest::endDateTime) { notNull().whenever { it.startDateTime != null }.withMessage("The end is needed when changing the time.") }
        ruleFor(BookingPutRequest::startDateTime) { notNull().whenever { it.endDateTime != null }.withMessage("The start is needed when changing the time.") }
    }

