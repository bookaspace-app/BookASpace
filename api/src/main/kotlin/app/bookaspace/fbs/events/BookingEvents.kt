package app.bookaspace.fbs.events

import java.time.OffsetDateTime
import java.util.UUID

/** What is published when a booking is made (the legacy event flow, which the application turns off: see `EventOptions`). */
class BookingCreatedEvent(
    var id: UUID = UUID(0, 0),
    var facilityName: String? = null,
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var startDateTime: OffsetDateTime? = null,
    var endDateTime: OffsetDateTime? = null,
    var userPhone: String? = null,
)

class BookingDeletedEvent(
    var id: UUID = UUID(0, 0),
    var facilityName: String? = null,
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var startDateTime: OffsetDateTime? = null,
    var endDateTime: OffsetDateTime? = null,
    var userPhone: String? = null,
    /** Who cancelled the booking, which may be someone else in the booker's unit. */
    var cancelledByPhone: String? = null,
)

class BookingUpdatedEvent(
    var id: UUID = UUID(0, 0),
    var facilityName: String? = null,
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
    var startDateTime: OffsetDateTime? = null,
    var endDateTime: OffsetDateTime? = null,
    /** The start before this update, if the time slot changed. */
    var previousStartDateTime: OffsetDateTime? = null,
    /** The end before this update, if the time slot changed. */
    var previousEndDateTime: OffsetDateTime? = null,
    var userPhone: String? = null,
)
