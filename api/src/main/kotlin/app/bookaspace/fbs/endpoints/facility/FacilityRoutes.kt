@file:UseSerializers(OffsetDateTimeSerializer::class)

package app.bookaspace.fbs.endpoints.facility

import app.bookaspace.fbs.dtos.BookingWithUser
import app.bookaspace.fbs.dtos.Facility
import app.bookaspace.fbs.dtos.TimeSlot
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.json.OffsetDateTimeSerializer
import java.time.OffsetDateTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Facility.TimeSlots.Get.Request")
class TimeSlotsRequest(
    /** From the query string. */
    var startTime: OffsetDateTime = OffsetDateTime.MIN,
    /** From the query string. */
    var endTime: OffsetDateTime = OffsetDateTime.MIN,
    /** From the route. */
    var name: String? = null,
)

/** `GET /Facility`, which lists what the signed in user can book, and `GET /Facility/{Name}/TimeSlots`, which shows what is booked in each half hour. */
fun registerFacility(r: Routes) {
    r.cookie {
        get("/Facility") { listFacilities() }
        get<TimeSlotsRequest>("/Facility/{Name}/TimeSlots") { timeSlots() }
    }
}

private suspend fun EndpointContext<NoRequest>.listFacilities() {
    val phone = principal?.claim("Phone")

    val user = core.userRepository.get { it.phone == phone }
    val unit = user.unit ?: throw IllegalStateException("User needs to have a unit in order to retrieve facility list.")

    val facilities = core.facilityRepository.getList()

    val eligible = facilities
        .filter { it.scope != null }
        .filter { it.availableForAll || it.scope!!.contains(unit) }

    sendOk(eligible.map { Facility(name = it.name, group = it.group, scope = it.scope) })
}

private suspend fun EndpointContext<TimeSlotsRequest>.timeSlots() {
    if (req.startTime >= req.endTime || req.startTime.minute % 30 != 0 || req.endTime.minute % 30 != 0) {
        throw IllegalStateException("Either the start time is greater than end time, or the time values provided are not in the correct intervals.")
    }

    val facility = core.facilityRepository.get { it.name == req.name }

    val users = core.userRepository.getByPhone()
    val bookings = core.slices.legacyBookings.bookingService.list()
    val overlapping = bookings
        .filter { it.facilityName == facility.name }
        .filter { b ->
            val start = b.startDateTime
            val end = b.endDateTime
            start != null && end != null && !start.toInstant().isAfter(req.endTime.toInstant()) && !end.toInstant().isBefore(req.startTime.toInstant())
        }
        .map { booking ->
            BookingWithUser(
                id = booking.id,
                facilityName = booking.facilityName,
                conduct = booking.conduct,
                description = booking.description,
                pocName = booking.pocName,
                pocPhone = booking.pocPhone,
                startDateTime = booking.startDateTime,
                endDateTime = booking.endDateTime,
                user = users[booking.userPhone ?: ""],
            )
        }

    var current = req.startTime
    val slots = mutableListOf<TimeSlot>()
    do {
        val newCurrent = current
        val newEnd = current.plusMinutes(30)
        current = current.plusMinutes(30)

        // `SingleOrDefault`: more than one booking in a slot is an error
        val inSlot = overlapping.filter { b ->
            b.startDateTime!!.toInstant().isBefore(newEnd.toInstant()) && b.endDateTime!!.toInstant().isAfter(newCurrent.toInstant())
        }
        if (inSlot.size > 1) throw IllegalStateException("Sequence contains more than one matching element")
        slots += TimeSlot(startDateTime = newCurrent, endDateTime = newEnd, booking = inSlot.firstOrNull())
    } while (currentCoroutineContext().isActive && current < req.endTime)

    sendOk(slots)
}
