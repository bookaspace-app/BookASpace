package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.assertStoredBookings
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class BookingDeleteTests {
    private val factory = DatabaseFbsApiFactory()

    private val client by lazy { factory.createClientFor(Users.BOOKER) }

    private val booking = Booking(
        id = UUID.randomUUID(),
        facilityName = "Eiger",
        conduct = "Section training",
        startDateTime = OffsetDateTime.now(ZoneOffset.UTC).plusDays(10),
        endDateTime = OffsetDateTime.now(ZoneOffset.UTC).plusDays(10).plusHours(2),
        userPhone = Users.BOOKER,
    )

    @BeforeEach
    fun addBooking() = runBlocking { factory.addBooking(booking) }

    @AfterEach
    fun close() = factory.close()

    private suspend fun delete(): HttpResponse = client.deleteIt("/Booking/${booking.id}")

    private suspend fun assertBookingIsGone() {
        factory.assertStoredBookings(0)

        val bookings = client.get("/Booking").json().jsonArray
        assertTrue(bookings.isEmpty())
    }

    @Test
    fun `Removes the booking and notifies subscribers`() = runBlocking {
        val response = delete()

        response.assertStatus(HttpStatusCode.NoContent)
        assertBookingIsGone()

        // The booker, their unit and the "All" group; not other units
        val messages = factory.telegram.waitForMessages(3)
        assertEquals(setOf(1001L, 1002L, 1003L), messages.map { it.chatId }.toSet())
        assertEquals(3, messages.size)
        assertTrue(messages.all { it.text.contains("CANCELLED") })
        assertTrue(messages.all { it.text.contains(booking.id.toString()) })
    }

    @Test
    fun `Succeeds when a notification cannot be delivered`() = runBlocking {
        factory.telegram.blockedChatIds.add(1003)

        val response = delete()

        response.assertStatus(HttpStatusCode.NoContent)
        assertBookingIsGone()
    }

    @ParameterizedTest
    @ValueSource(strings = ["/Booking/{id}", "/Admin/Bookings/{id}"])
    fun `Is documented as having no response body`(path: String) = runBlocking {
        // The generated web app client decodes whatever the spec says, so it must match the 204 sent
        val spec = client.get("/openapi/v1.json").json().jsonObject
        val responses = spec.getValue("paths").jsonObject.getValue(path).jsonObject.getValue("delete").jsonObject.getValue("responses").jsonObject
        val statusCodes = responses.keys.toList()

        assertTrue("204" in statusCodes)
        assertFalse("200" in statusCodes)
        assertFalse("content" in responses.getValue("204").jsonObject.keys)
    }

    @Test
    fun `Returns not found for an unknown booking`() = runBlocking {
        val response = client.deleteIt("/Booking/${UUID.randomUUID()}")

        response.assertStatus(HttpStatusCode.NotFound)
        factory.assertStoredBookings(1)
    }
}
