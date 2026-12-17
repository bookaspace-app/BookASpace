package app.bookaspace.endpoints.orgbookings

import app.bookaspace.endpoints.booking.PhoneBooking
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.assertStoredBookings
import app.bookaspace.testing.deleteIt
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach

/** Cancelling a booking made through the phone number sign-in, which needs the `Booking` endpoints of the LegacyBookings slice. */
class BookingCancelTests {
    /** A factory of its own for each test, as `[ClassDataSource]` without `Shared` made one. */
    private val factory = DatabaseApiFactory()

    @AfterEach
    fun close() = factory.close()

    private suspend fun addBooking(userPhone: String = Users.BOOKER): PhoneBooking {
        val start = LocalDate.now(ZoneOffset.UTC).plusDays(10).atStartOfDay().atOffset(ZoneOffset.UTC)
        val booking =
            PhoneBooking(
                id = UUID.randomUUID(),
                facilityName = "Field",
                title = "Section training",
                startDateTime = start,
                endDateTime = start.plusHours(2),
                userPhone = userPhone,
            )
        factory.addBooking(booking)
        return booking
    }

    private suspend fun cancel(phone: String, id: UUID): HttpResponse = factory.createClientFor(phone).use { it.deleteIt("/Booking/$id") }

    @Test
    fun `The booker can cancel their booking`() = runBlocking {
        val booking = addBooking()

        val response = cancel(Users.BOOKER, booking.id)

        response.assertStatus(HttpStatusCode.NoContent)
        factory.assertStoredBookings(0)
    }

    @Test
    fun `Someone in the same unit can cancel the booking and the booker is told who`() = runBlocking {
        val booking = addBooking()

        val response = cancel(Users.SAME_UNIT, booking.id)

        response.assertStatus(HttpStatusCode.NoContent)
        factory.assertStoredBookings(0)

        val messages = factory.telegram.waitForMessages(3)
        val toBooker = messages.filter { it.chatId == 1001L }.single()
        assertTrue(toBooker.text.contains("CANCELLED"))
        assertTrue(toBooker.text.contains("LTA Same Unit"))
        assertTrue(toBooker.text.contains(booking.id.toString()))
    }

    @Test
    fun `Other units cannot cancel the booking`() = runBlocking {
        val booking = addBooking()

        val response = cancel(Users.OTHER_UNIT, booking.id)

        response.assertStatus(HttpStatusCode.Forbidden)
        factory.assertStoredBookings(1)
        delay(200)
        assertTrue(factory.telegram.messages.isEmpty())
    }

    @Test
    fun `Cancelling a missing booking is not found`() = runBlocking {
        val response = cancel(Users.BOOKER, UUID.randomUUID())

        response.assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `Requires a signed in user`() = runBlocking {
        val booking = addBooking()

        val response = factory.createClient().use { it.deleteIt("/Booking/${booking.id}") }

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        factory.assertStoredBookings(1)
    }
}
