package app.bookaspace.endpoints

import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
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

/** The small endpoints of the phone number sign-in: `Auth/Me`, `NominalRoll` and `Admin/Users`, as someone who is signed in. */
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
            listOf("unit", "name", "phone", "telegramChatId", "notificationGroup", "isAdmin", "row"),
            user.keys.toList(),
        )
        assertEquals("CPT Booker", user.getValue("name").jsonPrimitive.content)
        assertEquals("Unit", user.getValue("notificationGroup").jsonPrimitive.content)
    }

    @Test
    fun `Without signing in the endpoints are refused`() = runBlocking {
        val client = factory.createClient()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/Auth/Me").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/NominalRoll").status)
    }

    @Test
    fun `A user who is not in the list gets a server error`() = runBlocking {
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor("6500000000").get("/Auth/Me").status)
    }

    @Test
    fun `The nominal roll is listed`() = runBlocking {
        factory.createClientFor(Users.BOOKER).get("/NominalRoll").assertStatus(HttpStatusCode.OK)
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
}
