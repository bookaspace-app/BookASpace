package app.bookaspace.endpoints

import app.bookaspace.endpoints.booking.PhoneBooking
import app.bookaspace.json.ApiJson
import app.bookaspace.testing.BookingTimes.json
import app.bookaspace.testing.BookingTimes.midnight
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.assertStoredBookings
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach

class BookingBatchTests {
    private val factory = DatabaseApiFactory()

    private val client: HttpClient by lazy { factory.createClientFor(Users.BOOKER) }

    @AfterEach
    fun close() = factory.close()

    private suspend fun readBookings(response: HttpResponse): List<PhoneBooking> =
        ApiJson.reader.decodeFromString(ListSerializer(PhoneBooking.serializer()), response.bodyAsText())

    /** Makes three bookings together, and what they came back as. */
    private suspend fun createThree(): List<PhoneBooking> {
        val response = postBatch(
            slot("Eiger", midnight(10), midnight(11)),
            slot("Field", midnight(11).plusHours(8), midnight(11).plusHours(12)),
            slot("Field", midnight(12).plusHours(8), midnight(12).plusHours(12)),
        )
        response.assertStatus(HttpStatusCode.OK)
        return readBookings(response)
    }

    private fun slot(facility: String, start: OffsetDateTime, end: OffsetDateTime) =
        """{"facilityName":"$facility","startDateTime":"${json(start)}","endDateTime":"${json(end)}"}"""

    private suspend fun postBatch(vararg slots: String, who: HttpClient = client): HttpResponse =
        who.postJson(
            "/Booking/Batch",
            """{"title":"Design review","description":"Bring water","contactName":"Sam Lee","contactPhone":"6591234567","slots":[${slots.joinToString(",")}]}""",
        )

    private data class Error(val name: String, val reason: String, val code: String?)

    private suspend fun errorsOf(response: HttpResponse): List<Error> =
        response.json().jsonObject.getValue("errors").jsonArray.map {
            val e = it.jsonObject
            Error(e.getValue("name").jsonPrimitive.content, e.getValue("reason").jsonPrimitive.content, e["code"]?.jsonPrimitive?.content)
        }

    private suspend fun listBookings(): List<JsonElement> = client.get("/Booking").json().jsonArray

    @Test
    fun `Creates every slot`() = runBlocking {
        val response = postBatch(
            slot("Eiger", midnight(10), midnight(11)),
            slot("Field", midnight(11).plusHours(8), midnight(11).plusHours(12)),
            slot("Field", midnight(12).plusHours(8), midnight(12).plusHours(12)),
        )

        response.assertStatus(HttpStatusCode.OK)
        val created = readBookings(response)
        assertEquals(3, created.size)
        assertTrue(created.all { it.id != UUID(0, 0) })
        assertTrue(created.all { it.title == "Design review" })
        assertEquals(listOf<String?>("Eiger", "Field", "Field"), created.map { it.facilityName })
        assertEquals(midnight(10).toInstant(), created[0].startDateTime!!.toInstant())
        assertEquals(midnight(11).toInstant(), created[0].endDateTime!!.toInstant())

        factory.assertStoredBookings(3)
    }

    private suspend fun postBatchWith(fields: String): HttpResponse =
        client.postJson("/Booking/Batch", """{"title":"Design review",$fields"slots":[${slot("Eiger", midnight(10), midnight(11))}]}""")

    @Test
    fun `What a booking holds is limited to what it can store`() = runBlocking {
        for (fields in listOf(""""description":"${"a".repeat(2001)}",""", """"contactName":"${"a".repeat(201)}",""", """"contactPhone":"${"1".repeat(33)}",""")) {
            val response = postBatchWith(fields)

            response.assertStatus(HttpStatusCode.BadRequest)
            val error = errorsOf(response).single()
            assertEquals("description", error.name)
            assertEquals("Event information is too long.", error.reason)
            assertEquals("EX14", error.code)
        }
        factory.assertStoredBookings(0)

        postBatchWith(""""description":"${"a".repeat(2000)}","contactName":"${"a".repeat(200)}","contactPhone":"${"1".repeat(32)}",""").assertStatus(HttpStatusCode.OK)
        factory.assertStoredBookings(1)
    }

    @Test
    fun `A title of more than 100 characters is refused`() = runBlocking {
        val response = client.postJson("/Booking/Batch", """{"title":"${"a".repeat(101)}","slots":[${slot("Eiger", midnight(10), midnight(11))}]}""")

        response.assertStatus(HttpStatusCode.BadRequest)
        factory.assertStoredBookings(0)
    }

    @Test
    fun `Created bookings are listed`() = runBlocking {
        val response = postBatch(
            slot("Eiger", midnight(10), midnight(11)),
            slot("Field", midnight(10), midnight(11)),
        )
        response.assertStatus(HttpStatusCode.OK)

        assertEquals(2, listBookings().size)
    }

    @Test
    fun `Consecutive whole days do not clash`() = runBlocking {
        val response = postBatch(
            slot("Eiger", midnight(10), midnight(11)),
            slot("Eiger", midnight(11), midnight(12)),
            slot("Eiger", midnight(12), midnight(13)),
        )

        response.assertStatus(HttpStatusCode.OK)
        factory.assertStoredBookings(3)
    }

    @Test
    fun `A multi-day slot is one booking`() = runBlocking {
        val response = postBatch(slot("Eiger", midnight(10), midnight(13)))

        response.assertStatus(HttpStatusCode.OK)
        val created = readBookings(response).single()
        assertEquals(midnight(13).toInstant(), created.endDateTime!!.toInstant())
    }

    @Test
    fun `A clash with an existing booking fails the whole batch`() = runBlocking {
        val existing = PhoneBooking(
            id = UUID.randomUUID(),
            facilityName = "Field",
            title = "Existing",
            startDateTime = midnight(11).plusHours(9),
            endDateTime = midnight(11).plusHours(10),
            userPhone = Users.SAME_TEAM,
        )
        factory.addBooking(existing)

        val response = postBatch(
            slot("Eiger", midnight(11), midnight(12)),
            slot("Field", midnight(11).plusHours(8), midnight(11).plusHours(12)),
        )

        response.assertStatus(HttpStatusCode.BadRequest)
        val error = errorsOf(response).single()
        assertEquals("slots[1]", error.name)
        assertEquals("EX10", error.code)
        assertTrue(error.reason.contains(existing.id.toString()))

        factory.assertStoredBookings(1)
        delay(200)
        assertTrue(factory.telegram.messages.isEmpty())
    }

    @Test
    fun `Overlapping slots in the same batch fail the whole batch`() = runBlocking {
        val response = postBatch(
            slot("Field", midnight(11).plusHours(8), midnight(11).plusHours(12)),
            slot("Eiger", midnight(11).plusHours(8), midnight(11).plusHours(12)),
            slot("Field", midnight(11).plusHours(11), midnight(11).plusHours(13)),
        )

        response.assertStatus(HttpStatusCode.BadRequest)
        val error = errorsOf(response).single()
        assertEquals("slots[2]", error.name)
        assertEquals("EX11", error.code)
        assertEquals("Overlaps with slot 1 in this batch", error.reason)
        factory.assertStoredBookings(0)
    }

    @Test
    fun `Every clash is reported`() = runBlocking {
        factory.addBooking(
            PhoneBooking(
                id = UUID.randomUUID(),
                facilityName = "Eiger",
                startDateTime = midnight(10).plusHours(7),
                endDateTime = midnight(10).plusHours(9),
                userPhone = Users.SAME_TEAM,
            ),
        )

        val response = postBatch(
            slot("Eiger", midnight(10), midnight(11)),
            slot("Field", midnight(10), midnight(11)),
            slot("Field", midnight(10).plusHours(12), midnight(10).plusHours(14)),
        )

        response.assertStatus(HttpStatusCode.BadRequest)
        val errors = errorsOf(response)
        assertEquals(listOf("slots[0]", "slots[2]"), errors.map { it.name })
        assertEquals(listOf<String?>("EX10", "EX11"), errors.map { it.code })
    }

    @Test
    fun `Facilities the user may not book fail the whole batch`() = runBlocking {
        val response = postBatch(
            slot("Eiger", midnight(10), midnight(11)),
            slot("Gym", midnight(10), midnight(11)),
            slot("Moon Base", midnight(10), midnight(11)),
        )

        response.assertStatus(HttpStatusCode.BadRequest)
        val errors = errorsOf(response)
        assertEquals(listOf("slots[1]", "slots[2]"), errors.map { it.name })
        assertEquals(listOf<String?>("EX13", "EX12"), errors.map { it.code })
        factory.assertStoredBookings(0)
    }

    @Test
    fun `Invalid slots are rejected`() = runBlocking {
        val past = postBatch(slot("Eiger", midnight(-1), midnight(0)))
        past.assertStatus(HttpStatusCode.BadRequest)
        val pastError = errorsOf(past).single()
        assertEquals("Start Date Time must be in the future", pastError.reason)
        assertTrue(pastError.name.startsWith("slots[0]"))

        val unaligned = postBatch(slot("Eiger", midnight(10).plusMinutes(15), midnight(11)))
        unaligned.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(errorsOf(unaligned).any { it.reason == "Duration must be in 30 minute intervals" })

        val backwards = postBatch(slot("Eiger", midnight(11), midnight(10)))
        backwards.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(errorsOf(backwards).any { it.reason == "End time must be after start time" })

        val empty = postBatch()
        empty.assertStatus(HttpStatusCode.BadRequest)

        val tooMany = postBatch(*(0 until 51).map { slot("Eiger", midnight(10 + it), midnight(11 + it)) }.toTypedArray())
        tooMany.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(errorsOf(tooMany).any { it.reason == "A batch can have at most 50 bookings" })

        factory.assertStoredBookings(0)
    }

    @Test
    fun `Title is required`() = runBlocking {
        val response = client.postJson("/Booking/Batch", """{"title":"","slots":[${slot("Eiger", midnight(10), midnight(11))}]}""")

        response.assertStatus(HttpStatusCode.BadRequest)
        factory.assertStoredBookings(0)
    }

    @Test
    fun `Concurrent overlapping batches cannot both succeed`() = runBlocking {
        val otherClient = factory.createClientFor(Users.SAME_TEAM)
        val body = """{"title":"Race","slots":[${slot("Eiger", midnight(10), midnight(11))},${slot("Field", midnight(10), midnight(11))}]}"""

        val responses = listOf(
            async { client.postJson("/Booking/Batch", body) },
            async { otherClient.postJson("/Booking/Batch", body) },
        ).awaitAll()

        assertEquals(1, responses.count { it.status == HttpStatusCode.OK })
        assertEquals(1, responses.count { it.status == HttpStatusCode.BadRequest })
        factory.assertStoredBookings(2)
    }

    @Test
    fun `Requires a signed in user`() = runBlocking {
        val anonymous = factory.createClient()
        val response = anonymous.postJson("/Booking/Batch", """{"title":"x","slots":[]}""")

        response.assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Single bookings still work and clash with batch bookings`() = runBlocking {
        val batch = postBatch(slot("Eiger", midnight(10), midnight(11)))
        batch.assertStatus(HttpStatusCode.OK)

        val single = client.postJson(
            "/Booking",
            """{"title":"Single","facilityName":"Field","startDateTime":"${json(midnight(10).plusHours(8))}","endDateTime":"${json(midnight(10).plusHours(9))}"}""",
        )
        single.assertStatus(HttpStatusCode.Created)

        val clash = client.postJson(
            "/Booking",
            """{"title":"Clash","facilityName":"Eiger","startDateTime":"${json(midnight(10).plusHours(8))}","endDateTime":"${json(midnight(10).plusHours(9))}"}""",
        )
        clash.assertStatus(HttpStatusCode.BadRequest)
        factory.assertStoredBookings(2)
    }

    @Test
    fun `Sends one message about all the bookings to each person`() = runBlocking {
        val created = createThree()

        // One message to the booker, their team and the "All" group, not one for each booking; none to other teams
        factory.telegram.waitForMessages(3)
        delay(300)
        val messages = factory.telegram.messages.toList()
        assertEquals(3, messages.size)
        assertEquals(setOf(1001L, 1002L, 1003L), messages.map { it.chatId }.toSet())
        val texts = messages.map { it.text }
        assertTrue(texts.all { it.contains("CREATED") && it.contains("3 bookings") })
        // Each booking is listed, with a short reference
        assertTrue(texts.all { it.contains("Eiger") && it.contains("Field") })
        for (booking in created) {
            assertTrue(texts.all { it.contains(booking.id.toString().replace("-", "").substring(0, 8)) })
        }
    }
}
