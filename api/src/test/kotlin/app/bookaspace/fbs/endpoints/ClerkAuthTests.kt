package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.UserAccount
import app.bookaspace.fbs.data.entities.UserAccounts
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.ClerkTestIssuer
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.FbsApiFactory
import app.bookaspace.fbs.testing.SigningKey
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.json
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Signing in with a session token from Clerk, which is checked against Clerk's keys. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClerkAuthTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun get(token: String?, path: String = "/Me"): HttpResponse =
        factory.createClient().get(path) { if (token != null) header(HttpHeaders.Authorization, "Bearer $token") }

    private suspend fun account(clerkUserId: String): UserAccount? = factory.db.selectOne(UserAccounts, "WHERE ClerkUserId = ?", clerkUserId)

    private suspend fun accountCount(clerkUserId: String): Long = factory.db.count("SELECT COUNT(*) FROM UserAccount WHERE ClerkUserId = ?", clerkUserId)

    @Test
    fun `A session token from Clerk signs in and makes an account from what it says`() = runBlocking {
        val response = get(factory.clerk.token("user_first", "first@example.com", "First Person"))

        assertEquals(HttpStatusCode.OK, response.status)
        val me = response.json().jsonObject
        assertEquals("First Person", me.getValue("name").jsonPrimitive.content)
        assertEquals("first@example.com", me.getValue("email").jsonPrimitive.content)
        assertEquals(0, me.getValue("memberships").jsonArray.size)
        val account = account("user_first")!!
        assertEquals(account.id.toString(), me.getValue("id").jsonPrimitive.content)
    }

    @Test
    fun `The same person is the same account and what changed at Clerk is kept`() = runBlocking {
        val id = get(factory.clerk.token("user_twice", "old@example.com", "Old Name")).json().jsonObject.getValue("id").jsonPrimitive.content

        val me = get(factory.clerk.token("user_twice", "new@example.com", "New Name")).json().jsonObject

        assertEquals(id, me.getValue("id").jsonPrimitive.content)
        assertEquals("New Name", me.getValue("name").jsonPrimitive.content)
        assertEquals(1L, accountCount("user_twice"))
        assertEquals("new@example.com", account("user_twice")!!.email)
    }

    @Test
    fun `Requests at the same moment from someone new make one account`() = runBlocking {
        // Somebody's first request, several at once, and again for a number of people, as it takes luck for
        // two of them to look for the account before either has made it
        for (person in 0 until 25) {
            val userId = "user_busy_$person"
            val token = factory.clerk.token(userId)

            val responses = coroutineScope { (0 until 8).map { async(Dispatchers.IO) { get(token) } }.awaitAll() }

            assertEquals(listOf(HttpStatusCode.OK), responses.map { it.status }.distinct())
            assertEquals(1L, accountCount(userId))
        }
    }

    @Test
    fun `Without a token or with one that is not a token it is unauthorized`() = runBlocking {
        val none = get(null)
        assertEquals(HttpStatusCode.Unauthorized, none.status)
        assertEquals("Bearer", none.headers[HttpHeaders.WWWAuthenticate])
        val junk = get("not.a.token")
        assertEquals(HttpStatusCode.Unauthorized, junk.status)
        assertTrue(junk.headers[HttpHeaders.WWWAuthenticate]!!.startsWith("Bearer error=\"invalid_token\""))
    }

    @Test
    fun `A token that has expired is unauthorized`() = runBlocking {
        assertEquals(HttpStatusCode.Unauthorized, get(factory.clerk.token("user_late", validFor = Duration.ofMinutes(-5))).status)
    }

    @Test
    fun `A token signed with someone elses key is unauthorized`() = runBlocking {
        assertEquals(HttpStatusCode.Unauthorized, get(factory.clerk.token("user_forged", signWith = ClerkTestIssuer.anotherKey())).status)
        assertNull(account("user_forged"))
    }

    @Test
    fun `A token from another issuer is unauthorized`() = runBlocking {
        assertEquals(HttpStatusCode.Unauthorized, get(factory.clerk.token("user_elsewhere", issuer = "https://someone-else.example")).status)
    }

    @Test
    fun `A token that was issued to another app is unauthorized`() = runBlocking {
        val other = get(factory.clerk.token("user_other_app", authorizedParty = "https://another-app.example"))
        val none = get(factory.clerk.token("user_no_app", authorizedParty = null))

        assertEquals(HttpStatusCode.Unauthorized, other.status)
        assertEquals(HttpStatusCode.Unauthorized, none.status)
        assertNull(account("user_other_app"))
    }

    @Test
    fun `A token with a different algorithm is unauthorized`() = runBlocking {
        // Signed with a key of its own, with another algorithm than the one that is accepted
        assertEquals(HttpStatusCode.Unauthorized, get(factory.clerk.token("user_hs", signWith = SigningKey.Secret(ByteArray(64)), algorithm = "HS256")).status)
        // And one that says it needs no signature (not in the C# test)
        assertEquals(HttpStatusCode.Unauthorized, get(factory.clerk.token("user_none", algorithm = "none")).status)
    }

    @Test
    fun `An account that was deleted is unauthorized even with a token that has not expired`() = runBlocking {
        val token = factory.clerk.token("user_gone")
        assertEquals(HttpStatusCode.OK, get(token).status)
        factory.db.execute("UPDATE UserAccount SET DeletedAt = ? WHERE ClerkUserId = ?", Instant.now(), "user_gone")

        assertEquals(HttpStatusCode.Unauthorized, get(token).status)
    }

    @Test
    fun `What the account belongs to is listed and what it has left is not`() = runBlocking {
        val token = factory.clerk.token("user_member", name = "A Member")
        val accountId = UUID.fromString(get(token).json().jsonObject.getValue("id").jsonPrimitive.content)
        factory.db.execute(
            "UPDATE TenantMember SET UserId = ?, Status = ?, Role = ? WHERE Id = ?",
            accountId, MemberStatus.Active, MemberRole.Admin, factory.memberIdOf(Users.ADMIN),
        )
        // And an organisation they have left
        val other = factory.createOrg()
        factory.db.insert(TenantMembers, TenantMember(id = UUID.randomUUID(), tenantId = other.tenantId, userId = accountId, displayName = "Left", status = MemberStatus.Removed))

        val me = get(token).json().jsonObject

        val membership = me.getValue("memberships").jsonArray.single().jsonObject
        assertEquals(factory.slug, membership.getValue("tenantSlug").jsonPrimitive.content)
        assertEquals("MAJ Admin", membership.getValue("displayName").jsonPrimitive.content)
        assertEquals("Active", membership.getValue("status").jsonPrimitive.content)
    }

    @Test
    fun `The phone number and cookie sign in is unaffected`() = runBlocking {
        assertEquals(HttpStatusCode.OK, factory.createClientFor(Users.BOOKER).get("/Booking").status)
        // And a token from Clerk is not what those endpoints ask for
        assertEquals(HttpStatusCode.Unauthorized, get(factory.clerk.token("user_legacy"), "/Booking").status)
    }

    @Test
    fun `Without Clerk turned on there is nothing for it`() = runBlocking {
        DatabaseFbsApiFactory().use { plain ->
            assertEquals(HttpStatusCode.NotFound, plain.createClient().get("/Me").status)
        }
    }

    @Test
    fun `Clerk without the database refuses to start and says why`() {
        object : FbsApiFactory() {
            override fun configure() {
                super.configure()
                useSetting("Clerk:Issuer", ClerkTestIssuer.ISSUER)
                useSetting("Clerk:AuthorizedParties:0", ClerkTestIssuer.APP)
            }
        }.use { f ->
            val e = assertFailsWith<IllegalStateException> { f.createClient() }
            assertTrue(e.message!!.contains("ConnectionStrings:db"), e.toString())
        }
    }

    @Test
    fun `Clerk without authorized parties refuses to start and says why`() {
        object : DatabaseFbsApiFactory() {
            override fun configure() {
                super.configure()
                useSetting("Clerk:Issuer", ClerkTestIssuer.ISSUER)
            }
        }.use { f ->
            val e = assertFailsWith<Exception> { f.createClient() }
            assertTrue(e.toString().contains("Clerk:AuthorizedParties"), e.toString())
        }
    }
}
