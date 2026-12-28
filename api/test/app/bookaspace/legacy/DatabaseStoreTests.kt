package app.bookaspace.legacy

import app.bookaspace.data.Repositories
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.TestDatabase
import app.bookaspace.testing.TestTenant
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** What the phone number sign-in's people, facilities and roster do that the API tests, which go through the same seeded people every time, don't reach. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DatabaseStoreTests {
    private val factory = DatabaseApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun JsonElement.facility(name: String) = jsonArray.map { it.jsonObject }.singleOrNull { it.getValue("name").jsonPrimitive.content == name }

    @Test
    fun `A facility nobody can book is not listed`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addFacility("Nobody")

        val users = PhoneUsers(tenancy.repos, tenancy.slug)

        assertEquals(tenancy.tenantId, users.tenantId())
        assertNull(factory.createClientFor(Users.BOOKER).get("/facility").json().facility("Nobody"))
    }

    @Test
    fun `A facility open to everyone is scoped to All`() = runBlocking {
        factory.repos.facilities.insert(app.bookaspace.facilities.Facility(UUID.randomUUID(), factory.tenantId, "Everyone", isAvailableToAll = true))

        val facility = factory.createClientFor(Users.BOOKER).get("/facility").json().facility("Everyone")!!

        assertEquals(listOf("All"), facility.getValue("scope").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `Facilities of another tenant are not seen`() = runBlocking {
        val names = DatabaseApiFactory().use { own ->
            TestTenant.create().addFacility("Theirs", all = true)
            own.createClientFor(Users.BOOKER).get("/facility").json().jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        }

        assertEquals(listOf("Eiger", "Field"), names)
    }

    @Test
    fun `A member is a user with their team and a phone number the way the api shows it`() = runBlocking {
        val user = factory.createClientFor(Users.ADMIN).get("/auth/me").json().jsonObject

        assertEquals("Pat Admin", user.getValue("name").jsonPrimitive.content)
        assertEquals("Ops team", user.getValue("teamName").jsonPrimitive.content)
        assertEquals(Users.ADMIN, user.getValue("phone").jsonPrimitive.content)
        assertEquals("true", user.getValue("isAdmin").jsonPrimitive.content)
    }

    @Test
    fun `A member with no team or phone is still a user, and one who has left is not`() = runBlocking {
        val tenancy = TestTenant.create()
        tenancy.addMember("Nobody", phone = null)
        tenancy.addMember("Here", "+6591111111")
        tenancy.addMember("Gone", "+6592222222", status = MemberStatus.Removed)
        val users = PhoneUsers(tenancy.repos, tenancy.slug)

        val all = users.toUsers(users.all())

        assertEquals(setOf("Nobody", "Here"), all.map { it.name }.toSet())
        assertNull(all.single { it.name == "Nobody" }.teamName)
        assertNull(all.single { it.name == "Nobody" }.phone)
        assertNull(users.find("6592222222"))
    }

    @Test
    fun `Making someone an admin changes their role only`() = runBlocking {
        factory.addUser("Design team", "Sam Lee", "6597778888", "4242", "Team")

        val made = factory.createClientFor(Users.ADMIN).postJson("/admin/users/6597778888/admin", "{}")

        made.assertStatus(HttpStatusCode.OK)
        val member = factory.repos.members.findByPhone(factory.tenantId, "+6597778888")!!
        assertEquals(MemberRole.Admin, member.role)
        assertEquals("4242", member.legacyTelegramChatId)
        assertEquals(NotificationScope.Team, member.notificationScope)
        assertEquals("Sam Lee", member.displayName)
    }

    @Test
    fun `Making someone who is not a member an admin fails`() = runBlocking {
        val response = factory.createClientFor(Users.ADMIN).postJson("/admin/users/6590000000/admin", "{}")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
    }

    @Test
    fun `The roster has phone numbers the way the api shows them, once each`() = runBlocking {
        val signIn = factory.repos.phoneSignIn
        signIn.saveRosterEntry(RosterEntry(UUID.randomUUID(), factory.tenantId, "Sam Roster", "Design team", "+6598765432"))

        val roster = factory.createClientFor(Users.BOOKER).get("/roster").json().jsonArray.single().jsonObject

        assertEquals("Sam Roster", roster.getValue("name").jsonPrimitive.content)
        assertEquals("Design team", roster.getValue("teamName").jsonPrimitive.content)
        assertEquals("6598765432", roster.getValue("phone").jsonPrimitive.content)
    }

    @Test
    fun `A tenant that does not exist says how to fix it`() = runBlocking {
        val users = PhoneUsers(Repositories(TestDatabase.shared().connect()), "no-such-tenant")

        val exception = assertFailsWith<IllegalStateException> { users.tenantId() }

        assertTrue(exception.message!!.contains("no-such-tenant"))
        assertTrue(exception.message!!.contains("PHONE_TENANT_SLUG"))
    }

    @Test
    fun `The phone number sign-in without a tenant slug says that it is required`() = runBlocking {
        val users = PhoneUsers(Repositories(TestDatabase.shared().connect()), null)

        val exception = assertFailsWith<IllegalStateException> { users.tenantId() }

        assertTrue(exception.message!!.contains("PHONE_TENANT_SLUG is required"))
    }
}
