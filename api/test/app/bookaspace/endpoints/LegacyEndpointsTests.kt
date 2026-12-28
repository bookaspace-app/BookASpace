package app.bookaspace.endpoints

import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The small endpoints of the phone number sign-in: `auth/me`, `roster` and `admin/users`, as someone who is signed in. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LegacyEndpointsTests {
    private val factory = DatabaseApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `Me is the user as the API has always shown them`() = runBlocking {
        val response = factory.createClientFor(Users.BOOKER).get("/auth/me")

        response.assertStatus(HttpStatusCode.OK)
        val user = response.json().jsonObject
        assertEquals(
            listOf("teamName", "name", "phone", "telegramChatId", "notificationGroup", "isAdmin", "row"),
            user.keys.toList(),
        )
        assertEquals("Sam Booker", user.getValue("name").jsonPrimitive.content)
        assertEquals("Team", user.getValue("notificationGroup").jsonPrimitive.content)
    }

    @Test
    fun `Without signing in the endpoints are refused`() = runBlocking {
        val client = factory.createClient()

        assertEquals(HttpStatusCode.Unauthorized, client.get("/auth/me").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/roster").status)
    }

    @Test
    fun `A user who is not in the list gets a server error`() = runBlocking {
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor("6500000000").get("/auth/me").status)
    }

    @Test
    fun `The roster is listed`() = runBlocking {
        factory.createClientFor(Users.BOOKER).get("/roster").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Only an admin lists the users and changes who is an admin`() = runBlocking {
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor(Users.BOOKER).get("/admin/users").status)
        assertEquals(HttpStatusCode.InternalServerError, factory.createClientFor(Users.BOOKER).postJson("/admin/users/${Users.SAME_TEAM}/admin", "{}").status)

        val admin = factory.createClientFor(Users.ADMIN)
        val users = admin.get("/admin/users")
        users.assertStatus(HttpStatusCode.OK)
        assertEquals(5, users.json().jsonArray.count { it.jsonObject.getValue("phone").jsonPrimitive.content in setOf(Users.BOOKER, Users.SAME_TEAM, Users.ALL_GROUP, Users.OTHER_TEAM, Users.ADMIN) })

        fun toggle() = runBlocking {
            admin.postJson("/admin/users/${Users.OTHER_TEAM}/admin", "{}")
        }

        val made = toggle()
        made.assertStatus(HttpStatusCode.OK)
        assertEquals("true", made.json().jsonObject.getValue("isAdmin").jsonPrimitive.content)
        val undone = toggle()
        assertEquals("false", undone.json().jsonObject.getValue("isAdmin").jsonPrimitive.content)
    }
}
