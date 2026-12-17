package app.bookaspace.endpoints

import app.bookaspace.bookings.Booking
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The small endpoints of the phone number sign-in: `Auth/Me`, `Facility`, `Roster` and `Admin/Users`, as someone who is signed in. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LegacyEndpointsTests {
    private val factory = DatabaseApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `Me is the user as the API has always shown them`() = runBlocking {
        val response = factory.createClientFor(Users.BOOKER).get("/Auth/Me")

        response.assertStatus(HttpStatusCode.OK)
        val user = response.json().jsonObject
        assertEquals(
            listOf("teamName", "name", "phone", "telegramChatId", "notificationGroup", "isAdmin", "row"),
            user.keys.toList(),
        )
        assertEquals("CPT Booker", user.getValue("name").jsonPrimitive.content)
        assertEquals("Team", user.getValue("notificationGroup").jsonPrimitive.content)
    }

    @Test
    fun `Without signing in the endpoints are refused`() = runBlocking {
        val client = factory.createClient()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/Auth/Me").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/Facility").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/Roster").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/Facility/Field/TimeSlots").status)
    }

    private suspend fun facilitiesOf(phone: String): List<String> =
        factory.createClientFor(phone).get("/Facility").json().jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    @Test
    fun `Facilities are those that are for everyone, or for the user's team`() = runBlocking {
        assertEquals(listOf("Eiger", "Field"), facilitiesOf(Users.BOOKER))
        assertEquals(listOf("Eiger", "Field", "Gym"), facilitiesOf(Users.ALL_GROUP))
        assertEquals(listOf("Eiger"), facilitiesOf(Users.ADMIN))

        val field = factory.createClientFor(Users.BOOKER).get("/Facility").json().jsonArray[1].jsonObject
        assertEquals(listOf("name", "group", "scope"), field.keys.toList())
        assertEquals("Sports", field.getValue("group").jsonPrimitive.content)
        assertEquals(listOf("Alpha", "Bravo"), field.getValue("scope").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `A user who is not in the list gets a server error`() = runBlocking {
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor("6500000000").get("/Facility").status)
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor("6500000000").get("/Auth/Me").status)
    }

    @Test
    fun `The roster is listed`() = runBlocking {
        factory.createClientFor(Users.BOOKER).get("/Roster").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Only an admin lists the users and changes who is an admin`() = runBlocking {
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor(Users.BOOKER).get("/Admin/Users").status)
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor(Users.BOOKER).postJson("/Admin/Users/${Users.SAME_UNIT}/Admin", "{}").status)

        val admin = factory.createClientFor(Users.ADMIN)
        val users = admin.get("/Admin/Users")
        users.assertStatus(HttpStatusCode.OK)
        assertEquals(5, users.json().jsonArray.count { it.jsonObject.getValue("phone").jsonPrimitive.content in setOf(Users.BOOKER, Users.SAME_UNIT, Users.ALL_GROUP, Users.OTHER_UNIT, Users.ADMIN) })

        fun toggle() = runBlocking {
            admin.postJson("/Admin/Users/${Users.OTHER_UNIT}/Admin", "{}")
        }

        val made = toggle()
        made.assertStatus(HttpStatusCode.OK)
        assertEquals("true", made.json().jsonObject.getValue("isAdmin").jsonPrimitive.content)
        val undone = toggle()
        assertEquals("false", undone.json().jsonObject.getValue("isAdmin").jsonPrimitive.content)
    }

    @Test
    fun `Time slots show who has each half hour`() = runBlocking {
        val start = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS).plus(8, ChronoUnit.HOURS)
        factory.repos.bookings.insert(
            Booking(
                id = UUID.randomUUID(),
                tenantId = factory.tenantId,
                facilityId = factory.repos.facilities.findByName(factory.tenantId, "Field")!!.id,
                startsAt = start,
                endsAt = start.plus(1, ChronoUnit.HOURS),
                title = "Range",
                bookedByMemberId = factory.memberIdOf(Users.BOOKER),
            ),
        )

        val response = factory.createClientFor(Users.BOOKER).get("/Facility/Field/TimeSlots") {
            url {
                parameters.append("startTime", start.minus(30, ChronoUnit.MINUTES).toString())
                parameters.append("endTime", start.plus(2, ChronoUnit.HOURS).toString())
            }
        }

        response.assertStatus(HttpStatusCode.OK)
        val slots = response.json().jsonArray
        assertEquals(5, slots.size)
        assertNull(slots[0].jsonObject["booking"]?.takeIf { it.toString() != "null" })
        assertEquals("CPT Booker", slots[1].jsonObject.getValue("booking").jsonObject.getValue("user").jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals(slots[1].jsonObject.getValue("booking").toString(), slots[2].jsonObject.getValue("booking").toString())
        assertNull(slots[3].jsonObject["booking"]?.takeIf { it.toString() != "null" })
    }

    @Test
    fun `Time slots need times on the half hour that run forwards`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)

        for ((from, to) in listOf("2030-01-01T10:00:00Z" to "2030-01-01T10:00:00Z", "2030-01-01T10:15:00Z" to "2030-01-01T11:00:00Z", "2030-01-01T11:00:00Z" to "2030-01-01T10:00:00Z")) {
            val response = client.get("/Facility/Field/TimeSlots") {
                url {
                    parameters.append("startTime", from)
                    parameters.append("endTime", to)
                }
            }
            assertEquals(HttpStatusCode.InternalServerError, response.status)
        }
    }
}
