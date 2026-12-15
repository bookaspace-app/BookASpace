@file:UseSerializers(UuidSerializer::class)

package app.bookaspace.fbs.endpoints.admin.bookings

import app.bookaspace.fbs.endpoints.booking.bookingWithUser
import app.bookaspace.fbs.events.BookingDeletedEvent
import app.bookaspace.fbs.events.BookingUpdatedEvent
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.json.UuidSerializer
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Admin.Bookings.ById.Get.Request")
class GetRequest(var id: UUID = UUID(0, 0))

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Admin.Bookings.Delete.Request")
class DeleteRequest(var id: UUID = UUID(0, 0))

@Serializable
@SerialName("Fbs.WebApi.Endpoints.Admin.Bookings.Put.Request")
class PutRequest(
    var id: UUID = UUID(0, 0),
    var conduct: String? = null,
    var description: String? = null,
    var pocName: String? = null,
    var pocPhone: String? = null,
)

/**
 * What an admin of the phone number sign-in does with bookings: `GET /Admin/Bookings`, and `GET`, `PUT` and `DELETE /Admin/Bookings/{Id}`. All are
 * `AllowAnonymous` and look at the cookie themselves: somebody who isn't signed in, or isn't an admin, is told by an exception, which is a 500, as it always was.
 */
fun registerAdminBookings(r: Routes) {
    r.anonymous {
        get("/Admin/Bookings") { listBookings() }
        get<GetRequest>("/Admin/Bookings/{Id:guid}") { getBooking() }
        put<PutRequest>("/Admin/Bookings/{Id:guid}") { editBooking() }
        delete<DeleteRequest>("/Admin/Bookings/{Id:guid}") { deleteBooking() }
    }
}

private suspend fun EndpointContext<*>.requireAdmin(what: String): String {
    val phone = principal?.claim("Phone") ?: throw IllegalStateException("User does not exist")

    val currentUser = core.userRepository.find { it.phone == phone }
    if (currentUser?.isAdmin != true) throw IllegalStateException(what)

    return phone
}

private suspend fun EndpointContext<NoRequest>.listBookings() {
    requireAdmin("You do not have permission to access admin bookings.")

    val all = core.slices.legacyBookings.bookingService.list()
    val users = core.userRepository.getByPhone()

    val withUser = all.map { bookingWithUser(it, users[it.userPhone ?: ""]) }

    sendOk(withUser.sortedWith(compareByDescending { it.startDateTime?.toInstant() }))
}

private suspend fun EndpointContext<GetRequest>.getBooking() {
    requireAdmin("You do not have permission to access this booking.")

    val booking = core.slices.legacyBookings.bookingService.find(req.id)
    if (booking == null) {
        sendNotFound()
        return
    }

    val bookedBy = core.userRepository.find { it.phone == booking.userPhone }

    sendOk(bookingWithUser(booking, bookedBy))
}

private suspend fun EndpointContext<PutRequest>.editBooking() {
    val phone = requireAdmin("You do not have permission to edit bookings.")

    val bookingService = core.slices.legacyBookings.bookingService
    val booking = bookingService.find(req.id) ?: throw IllegalStateException("Booking does not exist.")

    booking.conduct = req.conduct
    booking.description = req.description
    booking.pocName = req.pocName
    booking.pocPhone = req.pocPhone

    bookingService.update(booking, phone, checkForClash = false)

    core.slices.legacyBookings.publisher.publish(
        BookingUpdatedEvent(
            id = booking.id,
            facilityName = booking.facilityName,
            conduct = booking.conduct,
            description = booking.description,
            pocName = booking.pocName,
            pocPhone = booking.pocPhone,
            startDateTime = booking.startDateTime,
            endDateTime = booking.endDateTime,
            userPhone = booking.userPhone,
        ),
    )

    sendOk(booking)
}

private suspend fun EndpointContext<DeleteRequest>.deleteBooking() {
    val phone = requireAdmin("You do not have permission to delete bookings.")

    val bookingService = core.slices.legacyBookings.bookingService
    val booking = bookingService.find(req.id) ?: throw IllegalStateException("Booking does not exist.")

    bookingService.delete(booking.id, phone)

    core.slices.legacyBookings.publisher.publish(
        BookingDeletedEvent(
            id = booking.id,
            facilityName = booking.facilityName,
            conduct = booking.conduct,
            description = booking.description,
            pocName = booking.pocName,
            pocPhone = booking.pocPhone,
            startDateTime = booking.startDateTime,
            endDateTime = booking.endDateTime,
            userPhone = booking.userPhone,
            cancelledByPhone = phone,
        ),
    )

    sendNoContent()
}
