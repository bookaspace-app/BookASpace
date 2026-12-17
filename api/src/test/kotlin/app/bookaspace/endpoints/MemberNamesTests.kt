package app.bookaspace.endpoints

import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * What somebody is called in an organisation, which starts as the name on their account and follows it, until it is made something
 * else there.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemberNamesTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun nameIn(tenantId: UUID, accountId: UUID): String = factory.repos.members.findByAccount(tenantId, accountId)!!.displayName

    private suspend fun renames(tenantId: UUID): Int = factory.repos.audit.recent(tenantId, 100).count { it.action == "member.renamed" }

    /** An organisation that the person signed in with the client makes, so they are called by the name on their account in it. */
    private suspend fun makeOrg(client: HttpClient): UUID {
        val slug = ClerkApiFactory.newSlug()
        client.postJson("/Tenants", """{"name":"Their Org","slug":"$slug","timeZone":"Asia/Singapore"}""").assertStatus(HttpStatusCode.Created)
        return factory.repos.tenants.findBySlug(slug)!!.id
    }

    @Test
    fun `Changing the name with clerk changes it where it was the same and nowhere else`() = runBlocking {
        val userId = ClerkApiFactory.newUserId()
        val before = factory.clientFor(userId, "Sam Lee Tan")
        val accountId = factory.accountIdOf(before)
        val same = makeOrg(before)
        // Somewhere they are called something else, somewhere they are waiting to be let in, and somewhere they have left
        val different = factory.createOrg().tenantId
        val waiting = factory.createOrg().tenantId
        val left = factory.createOrg().tenantId
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = different, accountId = accountId, displayName = "Sammy", status = MemberStatus.Active))
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = waiting, accountId = accountId, displayName = "Sam Lee Tan", status = MemberStatus.Pending))
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = left, accountId = accountId, displayName = "Sam Lee Tan", status = MemberStatus.Removed))

        val after = factory.clientFor(userId, "Lee Sam Tan")
        val me = after.get("/Me").json()
        // Asked again, there is nothing more to do
        after.get("/Me").json()

        assertEquals("Lee Sam Tan", me.jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals("Lee Sam Tan", nameIn(same, accountId))
        assertEquals("Lee Sam Tan", nameIn(waiting, accountId))
        assertEquals("Sammy", nameIn(different, accountId))
        assertEquals("Sam Lee Tan", nameIn(left, accountId))
        assertEquals(
            listOf("Lee Sam Tan", "Lee Sam Tan", "Sammy"),
            me.jsonObject.getValue("memberships").jsonArray.map { it.jsonObject.getValue("displayName").jsonPrimitive.content }.sorted(),
        )
        // The organisations it changed in say they did it
        assertEquals(1, renames(same))
        assertEquals(1, renames(waiting))
        assertEquals(0, renames(different))
        assertEquals(0, renames(left))
    }

    @Test
    fun `A member changes what they are called and by the name on their account it follows that again`() = runBlocking {
        val userId = ClerkApiFactory.newUserId()
        val client = factory.clientFor(userId, "Sam Lee Tan")
        val accountId = factory.accountIdOf(client)
        val tenantId = makeOrg(client)
        val slug = factory.repos.tenants.find(tenantId)!!.slug

        val response = client.putJson("/t/$slug/Me", """{"displayName":" CPT Tan "}""")

        response.assertStatus(HttpStatusCode.OK)
        val me = response.json().jsonObject
        assertEquals("Sammy", me.getValue("displayName").jsonPrimitive.content)
        assertEquals("Admin", me.getValue("role").jsonPrimitive.content)
        assertEquals("Sammy", client.get("/t/$slug").json().jsonObject.getValue("me").jsonObject.getValue("displayName").jsonPrimitive.content)
        val entry = factory.repos.audit.recent(tenantId, 100).first { it.action == "member.renamed" }
        val memberId = UUID.fromString(me.getValue("memberId").jsonPrimitive.content)
        assertEquals(memberId, entry.actorMemberId)
        assertEquals(memberId, entry.targetId)

        // Called something else, it stays when the name on the account changes
        val renamed = factory.clientFor(userId, "Lee Sam Tan")
        renamed.get("/Me").json()
        assertEquals("Sammy", nameIn(tenantId, accountId))

        // And back to the name on the account, it follows it again
        renamed.putJson("/t/$slug/Me", """{"displayName":"Lee Sam Tan"}""").assertStatus(HttpStatusCode.OK)
        factory.clientFor(userId, "Tan").get("/Me").json()
        assertEquals("Tan", nameIn(tenantId, accountId))
    }

    @Test
    fun `No name too long a one or somebody who is not in yet is refused`() = runBlocking {
        val org = factory.createOrg()
        val (member, memberId) = org.addMember("A Member")
        val (waiting, _) = org.addMember("Waiting", status = MemberStatus.Pending)
        val outsider = factory.clientFor(ClerkApiFactory.newUserId())

        member.putJson("/t/${org.slug}/Me", """{"displayName":"  "}""").assertStatus(HttpStatusCode.BadRequest)
        member.putJson("/t/${org.slug}/Me", """{"displayName":"${"a".repeat(201)}"}""").assertStatus(HttpStatusCode.BadRequest)
        waiting.putJson("/t/${org.slug}/Me", """{"displayName":"Let me in"}""").assertStatus(HttpStatusCode.Forbidden)
        outsider.putJson("/t/${org.slug}/Me", """{"displayName":"Not one of them"}""").assertStatus(HttpStatusCode.NotFound)
        assertEquals("A Member", factory.repos.members.find(memberId)!!.displayName)
        assertEquals(0, renames(org.tenantId))
    }
}
