package app.bookaspace.endpoints

import app.bookaspace.endpoints.booking.PhoneBooking
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The `Facility` endpoints of the phone number sign-in: the facilities a user may book, and their time slots. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FacilityTests {
    private val factory = DatabaseApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `Without signing in the endpoints are refused`() = runBlocking {
        val client = factory.createClient()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/facility").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/facility/Field/time-slots").status)
    }

    private suspend fun facilitiesOf(phone: String): List<String> =
        factory.createClientFor(phone).get("/facility").json().jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    @Test
    fun `Facilities are those that are for everyone, or for the user's team`() = runBlocking {
        assertEquals(listOf("Eiger", "Field"), facilitiesOf(Users.BOOKER))
        assertEquals(listOf("Eiger", "Field", "Gym"), facilitiesOf(Users.ALL_GROUP))
        assertEquals(listOf("Eiger"), facilitiesOf(Users.ADMIN))

        val field = factory.createClientFor(Users.BOOKER).get("/facility").json().jsonArray[1].jsonObject
        assertEquals(listOf("name", "category", "scope"), field.keys.toList())
        assertEquals("Sports", field.getValue("category").jsonPrimitive.content)
        assertEquals(listOf("Design team", "Support team"), field.getValue("scope").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `A facility is scoped to the names of the teams that can book it, and one open to everyone to All`() = runBlocking {
        val facilities = factory.createClientFor(Users.ALL_GROUP).get("/facility").json().jsonArray.associate {
            it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("scope").jsonArray.map { name -> name.jsonPrimitive.content }
        }

        assertEquals(mapOf("Eiger" to listOf("All"), "Field" to listOf("Design team", "Support team"), "Gym" to listOf("Support team")), facilities)
    }

    @Test
    fun `A user who is not a member gets a server error`() = runBlocking {
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor("6500000000").get("/facility").status)
    }

    @Test
    fun `Time slots show who has each half hour`() = runBlocking {
        val start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).withHour(8).withMinute(0).withSecond(0).withNano(0)
        factory.addBooking(
            PhoneBooking(startDateTime = start, endDateTime = start.plusHours(1), title = "Range", facilityName = "Field", userPhone = Users.BOOKER),
        )

        val response = factory.createClientFor(Users.BOOKER).get("/facility/Field/time-slots") {
            url {
                parameters.append("startTime", start.minusMinutes(30).toString())
                parameters.append("endTime", start.plusHours(2).toString())
            }
        }

        response.assertStatus(HttpStatusCode.OK)
        val slots = response.json().jsonArray
        assertEquals(5, slots.size)
        assertNull(slots[0].jsonObject["booking"]?.takeIf { it.toString() != "null" })
        assertEquals("Sam Booker", slots[1].jsonObject.getValue("booking").jsonObject.getValue("user").jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals(slots[1].jsonObject.getValue("booking").toString(), slots[2].jsonObject.getValue("booking").toString())
        assertNull(slots[3].jsonObject["booking"]?.takeIf { it.toString() != "null" })
    }

    @Test
    fun `Time slots need times on the half hour that run forwards`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)

        for ((from, to) in listOf("2030-01-01T10:00:00Z" to "2030-01-01T10:00:00Z", "2030-01-01T10:15:00Z" to "2030-01-01T11:00:00Z", "2030-01-01T11:00:00Z" to "2030-01-01T10:00:00Z")) {
            val response = client.get("/facility/Field/time-slots") {
                url {
                    parameters.append("startTime", from)
                    parameters.append("endTime", to)
                }
            }
            assertEquals(HttpStatusCode.InternalServerError, response.status)
        }
    }
}
