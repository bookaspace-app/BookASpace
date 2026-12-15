package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.json
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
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

/**
 * The rest of the C# `ClerkAuthTests`, which [ClerkAuthTests] (the foundation's) does not have: accounts that are kept between requests, made once, deleted, and
 * what they belong to. (The foundation's one test of tokens that are refused is the C# tests of an expired, forged, other-issuer, other-app and other-algorithm token.)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClerkAccountAuthTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun accountCount(clerkUserId: String): Long = factory.db.count("SELECT COUNT(*) FROM UserAccount WHERE ClerkUserId = ?", clerkUserId)

    private suspend fun getMe(token: String) = factory.createClient().get("/Me") { header(HttpHeaders.Authorization, "Bearer $token") }

    @Test
    fun `The same person is the same account and what changed at Clerk is kept`() = runBlocking {
        val first = getMe(factory.clerk.token("user_twice", "old@example.com", "Old Name"))
        val id = first.json().jsonObject.getValue("id").jsonPrimitive.content

        val me = getMe(factory.clerk.token("user_twice", "new@example.com", "New Name")).json().jsonObject

        assertEquals(id, me.getValue("id").jsonPrimitive.content)
        assertEquals("New Name", me.getValue("name").jsonPrimitive.content)
        assertEquals(1, accountCount("user_twice"))
        assertEquals("new@example.com", factory.db.query("SELECT Email FROM UserAccount WHERE ClerkUserId = ?", "user_twice") { it.stringOrNull(1) }.single())
    }

    @Test
    fun `Requests at the same moment from someone new make one account`() = runBlocking {
        // Somebody's first request, several at once, and again for a number of people, as it takes luck for
        // two of them to look for the account before either has made it
        for (person in 0 until 25) {
            val userId = "user_busy_$person"
            val token = factory.clerk.token(userId)

            val responses = coroutineScope {
                (0 until 8).map { async(Dispatchers.IO) { getMe(token) } }.awaitAll()
            }

            assertEquals(setOf(HttpStatusCode.OK), responses.map { it.status }.toSet())
            assertEquals(1, accountCount(userId))
        }
    }

    @Test
    fun `An account that was deleted is unauthorized even with a token that has not expired`() = runBlocking {
        val token = factory.clerk.token("user_gone")
        assertEquals(HttpStatusCode.OK, getMe(token).status)
        factory.db.execute("UPDATE UserAccount SET DeletedAt = ? WHERE ClerkUserId = ?", Instant.now(), "user_gone")

        assertEquals(HttpStatusCode.Unauthorized, getMe(token).status)
    }

    @Test
    fun `What the account belongs to is listed and what it has left is not`() = runBlocking {
        val token = factory.clerk.token("user_member", name = "A Member")
        val accountId = UUID.fromString(getMe(token).json().jsonObject.getValue("id").jsonPrimitive.content)
        factory.db.execute(
            "UPDATE TenantMember SET UserId = ?, Status = ?, Role = ? WHERE Id = ?",
            accountId,
            MemberStatus.Active,
            MemberRole.Admin,
            factory.memberIdOf(Users.ADMIN),
        )
        // And an organisation they have left
        val other = factory.createOrg()
        factory.db.insert(TenantMembers, TenantMember(id = UUID.randomUUID(), tenantId = other.tenantId, userId = accountId, displayName = "Left", status = MemberStatus.Removed))

        val me = getMe(token).json().jsonObject

        val membership = me.getValue("memberships").jsonArray.single().jsonObject
        assertEquals(factory.slug, membership.getValue("tenantSlug").jsonPrimitive.content)
        assertEquals("MAJ Admin", membership.getValue("displayName").jsonPrimitive.content)
        assertEquals("Active", membership.getValue("status").jsonPrimitive.content)
    }

    @Test
    fun `The phone number and cookie sign in is unaffected`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)

        assertEquals(HttpStatusCode.OK, client.get("/Booking").status)
        // And a token from Clerk is not what those endpoints ask for
        val clerk = factory.createClient().get("/Booking") { header(HttpHeaders.Authorization, "Bearer ${factory.clerk.token("user_legacy")}") }
        assertEquals(HttpStatusCode.Unauthorized, clerk.status)
    }
}
