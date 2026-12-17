package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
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
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun nameIn(tenantId: UUID, accountId: UUID): String =
        factory.db.selectOne(TenantMembers, "WHERE TenantId = ? AND UserId = ?", tenantId, accountId)!!.displayName

    private suspend fun renames(tenantId: UUID): Long =
        factory.db.count("SELECT COUNT(*) FROM AuditEntry WHERE TenantId = ? AND Action = ?", tenantId, "member.renamed")

    /** An organisation that the person signed in with the client makes, so they are called by the name on their account in it. */
    private suspend fun makeOrg(client: HttpClient): UUID {
        val slug = ClerkFbsApiFactory.newSlug()
        client.postJson("/Tenants", """{"name":"Their Org","slug":"$slug","timeZone":"Asia/Singapore"}""").assertStatus(HttpStatusCode.Created)
        return factory.db.queryOne("SELECT Id FROM Tenant WHERE Slug = ?", slug) { it.uuid(1) }!!
    }

    @Test
    fun `Changing the name with clerk changes it where it was the same and nowhere else`() = runBlocking {
        val userId = ClerkFbsApiFactory.newUserId()
        val before = factory.clientFor(userId, "Tan Ah Kow")
        val accountId = factory.accountIdOf(before)
        val same = makeOrg(before)
        // Somewhere they are called something else, somewhere they are waiting to be let in, and somewhere they have left
        val different = factory.createOrg().tenantId
        val waiting = factory.createOrg().tenantId
        val left = factory.createOrg().tenantId
        factory.db.insertAll(
            TenantMembers,
            listOf(
                TenantMember(id = UUID.randomUUID(), tenantId = different, userId = accountId, displayName = "CPT Tan", status = MemberStatus.Active),
                TenantMember(id = UUID.randomUUID(), tenantId = waiting, userId = accountId, displayName = "Tan Ah Kow", status = MemberStatus.Pending),
                TenantMember(id = UUID.randomUUID(), tenantId = left, userId = accountId, displayName = "Tan Ah Kow", status = MemberStatus.Removed),
            ),
        )

        val after = factory.clientFor(userId, "Ah Kow Tan")
        val me = after.get("/Me").json()
        // Asked again, there is nothing more to do
        after.get("/Me").json()

        assertEquals("Ah Kow Tan", me.jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals("Ah Kow Tan", nameIn(same, accountId))
        assertEquals("Ah Kow Tan", nameIn(waiting, accountId))
        assertEquals("CPT Tan", nameIn(different, accountId))
        assertEquals("Tan Ah Kow", nameIn(left, accountId))
        assertEquals(
            listOf("Ah Kow Tan", "Ah Kow Tan", "CPT Tan"),
            me.jsonObject.getValue("memberships").jsonArray.map { it.jsonObject.getValue("displayName").jsonPrimitive.content }.sorted(),
        )
        // The organisations it changed in say they did it
        assertEquals(1L, renames(same))
        assertEquals(1L, renames(waiting))
        assertEquals(0L, renames(different))
        assertEquals(0L, renames(left))
    }

    @Test
    fun `A member changes what they are called and by the name on their account it follows that again`() = runBlocking {
        val userId = ClerkFbsApiFactory.newUserId()
        val client = factory.clientFor(userId, "Tan Ah Kow")
        val accountId = factory.accountIdOf(client)
        val tenantId = makeOrg(client)
        val slug = factory.db.queryOne("SELECT Slug FROM Tenant WHERE Id = ?", tenantId) { it.string(1) }!!

        val response = client.putJson("/t/$slug/Me", """{"displayName":" CPT Tan "}""")

        response.assertStatus(HttpStatusCode.OK)
        val me = response.json().jsonObject
        assertEquals("CPT Tan", me.getValue("displayName").jsonPrimitive.content)
        assertEquals("Admin", me.getValue("role").jsonPrimitive.content)
        assertEquals("CPT Tan", client.get("/t/$slug").json().jsonObject.getValue("me").jsonObject.getValue("displayName").jsonPrimitive.content)
        val entry = factory.db.select(app.bookaspace.fbs.data.legacy.AuditEntries, "WHERE TenantId = ? AND Action = ?", tenantId, "member.renamed").first()
        val memberId = UUID.fromString(me.getValue("memberId").jsonPrimitive.content)
        assertEquals(memberId, entry.actorMemberId)
        assertEquals(memberId, entry.targetId)

        // Called something else, it stays when the name on the account changes
        val renamed = factory.clientFor(userId, "Ah Kow Tan")
        renamed.get("/Me").json()
        assertEquals("CPT Tan", nameIn(tenantId, accountId))

        // And back to the name on the account, it follows it again
        renamed.putJson("/t/$slug/Me", """{"displayName":"Ah Kow Tan"}""").assertStatus(HttpStatusCode.OK)
        factory.clientFor(userId, "Tan").get("/Me").json()
        assertEquals("Tan", nameIn(tenantId, accountId))
    }

    @Test
    fun `No name too long a one or somebody who is not in yet is refused`() = runBlocking {
        val org = factory.createOrg()
        val (member, memberId) = org.addMember("A Member")
        val (waiting, _) = org.addMember("Waiting", status = app.bookaspace.fbs.members.MemberStatus.Pending)
        val outsider = factory.clientFor(ClerkFbsApiFactory.newUserId())

        member.putJson("/t/${org.slug}/Me", """{"displayName":"  "}""").assertStatus(HttpStatusCode.BadRequest)
        member.putJson("/t/${org.slug}/Me", """{"displayName":"${"a".repeat(201)}"}""").assertStatus(HttpStatusCode.BadRequest)
        waiting.putJson("/t/${org.slug}/Me", """{"displayName":"Let me in"}""").assertStatus(HttpStatusCode.Forbidden)
        outsider.putJson("/t/${org.slug}/Me", """{"displayName":"Not one of them"}""").assertStatus(HttpStatusCode.NotFound)
        assertEquals("A Member", factory.db.find(TenantMembers, memberId)!!.displayName)
        assertEquals(0L, renames(org.tenantId))
    }
}
