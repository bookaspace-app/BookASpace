package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.json.DateTimeOffsets
import app.bookaspace.fbs.testing.BookingTimes.json
import app.bookaspace.fbs.testing.BookingTimes.midnight
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.assertStoredBookings
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach

class BookingUpdateTests {
    private val factory = DatabaseFbsApiFactory()

    private val client: HttpClient by lazy { factory.createClientFor(Users.BOOKER) }

    @AfterEach
    fun close() = factory.close()

    private suspend fun addBooking(facility: String, start: OffsetDateTime, end: OffsetDateTime, userPhone: String = Users.BOOKER): Booking {
        val booking = Booking(
            id = UUID.randomUUID(),
            facilityName = facility,
            conduct = "Section training",
            startDateTime = start,
            endDateTime = end,
            userPhone = userPhone,
        )
        factory.addBooking(booking)
        return booking
    }

    private suspend fun update(
        who: HttpClient,
        id: UUID,
        start: OffsetDateTime?,
        end: OffsetDateTime?,
        conduct: String = "Section training",
    ): HttpResponse {
        val times = buildString {
            // A time that is left out is null, as it is when the C# test serializes it
            append(""","startDateTime":${start?.let { "\"${json(it)}\"" } ?: "null"}""")
            append(""","endDateTime":${end?.let { "\"${json(it)}\"" } ?: "null"}""")
        }
        return who.postJson("/Booking/$id", """{"conduct":"$conduct","pocName":"CPT Booker","pocPhone":"6591234567"$times}""")
    }

    private suspend fun timesOf(id: UUID): Pair<OffsetDateTime, OffsetDateTime> {
        val booking = client.get("/Booking/$id").json().jsonObject
        return DateTimeOffsets.parse(booking.getValue("startDateTime").jsonPrimitive.content)!! to
            DateTimeOffsets.parse(booking.getValue("endDateTime").jsonPrimitive.content)!!
    }

    private suspend fun assertTimes(id: UUID, start: OffsetDateTime, end: OffsetDateTime) {
        val (s, e) = timesOf(id)
        assertEquals(start.toInstant(), s.toInstant())
        assertEquals(end.toInstant(), e.toInstant())
    }

    private suspend fun reasonsOf(response: HttpResponse): List<String> =
        response.json().jsonObject.getValue("errors").jsonArray.map { it.jsonObject.getValue("reason").jsonPrimitive.content }

    @Test
    fun `Moves a booking to a free slot and tells everyone the old time`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))

        val response = update(client, booking.id, midnight(11).plusHours(14), midnight(11).plusHours(16))

        response.assertStatus(HttpStatusCode.Created)
        assertTimes(booking.id, midnight(11).plusHours(14), midnight(11).plusHours(16))

        factory.assertStoredBookings(1)

        val messages = factory.telegram.waitForMessages(3)
        assertEquals(3, messages.size)
        assertTrue(messages.all { it.text.contains("Was:") })
    }

    @Test
    fun `A booking can move into its own slot`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))

        val response = update(client, booking.id, midnight(10).plusHours(9), midnight(10).plusHours(11))

        response.assertStatus(HttpStatusCode.Created)
        assertTimes(booking.id, midnight(10).plusHours(9), midnight(10).plusHours(11))
    }

    @Test
    fun `Moving onto another booking is rejected`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))
        val other = addBooking("Field", midnight(10).plusHours(12), midnight(10).plusHours(14), Users.OTHER_UNIT)
        addBooking("Eiger", midnight(10).plusHours(9), midnight(10).plusHours(13))

        val response = update(client, booking.id, midnight(10).plusHours(9), midnight(10).plusHours(13))

        response.assertStatus(HttpStatusCode.BadRequest)
        val reason = reasonsOf(response).single()
        assertTrue(reason.contains(other.id.toString()))
        assertTimes(booking.id, midnight(10).plusHours(8), midnight(10).plusHours(10))
        delay(200)
        assertTrue(factory.telegram.messages.isEmpty())
    }

    @Test
    fun `Invalid time slots are rejected`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))

        val past = update(client, booking.id, midnight(-1).plusHours(8), midnight(-1).plusHours(10))
        past.assertStatus(HttpStatusCode.BadRequest)
        assertTrue("Start Date Time must be in the future" in reasonsOf(past))

        val unaligned = update(client, booking.id, midnight(10).plusHours(8).plusMinutes(15), midnight(10).plusHours(10))
        unaligned.assertStatus(HttpStatusCode.BadRequest)
        assertTrue("Duration must be in 30 minute intervals" in reasonsOf(unaligned))

        val backwards = update(client, booking.id, midnight(10).plusHours(10), midnight(10).plusHours(8))
        backwards.assertStatus(HttpStatusCode.BadRequest)
        assertTrue("End time must be after start time" in reasonsOf(backwards))

        val onlyStart = update(client, booking.id, midnight(10).plusHours(9), null)
        onlyStart.assertStatus(HttpStatusCode.BadRequest)

        assertTimes(booking.id, midnight(10).plusHours(8), midnight(10).plusHours(10))
    }

    @Test
    fun `A booking that is over cannot be moved but its details can still change`() = runBlocking {
        val booking = addBooking("Field", midnight(-2).plusHours(8), midnight(-2).plusHours(10))

        val move = update(client, booking.id, midnight(10).plusHours(8), midnight(10).plusHours(10))
        move.assertStatus(HttpStatusCode.BadRequest)
        assertTrue("This booking is over, so its time can no longer be changed" in reasonsOf(move))

        val details = update(client, booking.id, booking.startDateTime, booking.endDateTime, conduct = "Renamed")
        details.assertStatus(HttpStatusCode.Created)
        assertTimes(booking.id, booking.startDateTime!!, booking.endDateTime!!)
    }

    @Test
    fun `Leaving out the times keeps the time slot`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))

        val response = update(client, booking.id, null, null, conduct = "Renamed")

        response.assertStatus(HttpStatusCode.Created)
        assertTimes(booking.id, midnight(10).plusHours(8), midnight(10).plusHours(10))
        val messages = factory.telegram.waitForMessages(3)
        assertEquals(3, messages.size)
        assertTrue(messages.all { !it.text.contains("Was:") })
    }

    @Test
    fun `Someone in the same unit can move a booking`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))
        val sameUnit = factory.createClientFor(Users.SAME_UNIT)

        val response = update(sameUnit, booking.id, midnight(10).plusHours(12), midnight(10).plusHours(14))

        response.assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `Other units cannot update a booking`() = runBlocking {
        val booking = addBooking("Field", midnight(10).plusHours(8), midnight(10).plusHours(10))
        val otherUnit = factory.createClientFor(Users.OTHER_UNIT)

        val response = update(otherUnit, booking.id, midnight(10).plusHours(12), midnight(10).plusHours(14))

        response.assertStatus(HttpStatusCode.Forbidden)
        assertTimes(booking.id, midnight(10).plusHours(8), midnight(10).plusHours(10))
    }

    @Test
    fun `Updating a missing booking is not found`() = runBlocking {
        val response = update(client, UUID.randomUUID(), null, null)

        response.assertStatus(HttpStatusCode.NotFound)
    }
}
