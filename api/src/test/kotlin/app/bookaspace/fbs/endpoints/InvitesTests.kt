package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantInvite
import app.bookaspace.fbs.data.legacy.TenantInvites
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.TestOrg
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Links that admins share for people to join with, and joining with one. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InvitesTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun invite(admin: HttpClient, slug: String, body: String = "{}"): Pair<UUID, String> {
        val response = admin.postJson("/t/$slug/Invites", body)
        response.assertStatus(HttpStatusCode.Created)
        val invite = response.json().jsonObject
        return UUID.fromString(invite.getValue("id").jsonPrimitive.content) to invite.getValue("token").jsonPrimitive.content
    }

    private fun newPerson(name: String? = "New Person"): HttpClient = factory.clientFor(ClerkFbsApiFactory.newUserId(), name)

    private suspend fun stored(id: UUID): TenantInvite = factory.db.find(TenantInvites, id)!!

    private suspend fun setRequireApproval(org: TestOrg, requireApproval: Boolean) =
        org.admin.putJson(
            "/t/${org.slug}/Settings",
            """{"name":"Test Org","timeZone":"Asia/Singapore","defaultCountryCode":"65","slotMinutes":30,"requireApproval":$requireApproval}""",
        )

    private suspend fun membersNamed(tenantId: UUID, name: String): Long =
        factory.db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ? AND DisplayName = ?", tenantId, name)

    private fun JsonElement.string(name: String): String = jsonObject.getValue(name).jsonPrimitive.content

    @Test
    fun `An admin makes a link which is shown once and only a hash of it is kept`() = runBlocking {
        val org = factory.createOrg()
        val unit = org.addTeam("Alpha")

        val response = org.admin.postJson("/t/${org.slug}/Invites", """{"unitId":"$unit","expiresInDays":3,"maxUses":5}""")

        response.assertStatus(HttpStatusCode.Created)
        val made = response.json()
        val token = made.string("token")
        assertTrue(token.length >= 43)
        assertTrue(token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' })
        val stored = stored(UUID.fromString(made.string("id")))
        assertNotEquals(token, stored.tokenHash)
        assertEquals(64, stored.tokenHash.length)
        assertEquals(unit, stored.unitId)
        assertEquals(5, stored.maxUses)
        assertTrue(stored.expiresAt > Instant.now().plus(Math.round(2.9 * 86400), ChronoUnit.SECONDS))
        assertTrue(stored.expiresAt < Instant.now().plus(Math.round(3.1 * 86400), ChronoUnit.SECONDS))
        assertEquals(MemberRole.Member, stored.role)
        // Nowhere in the database is the token itself
        assertFalse(factory.db.exists("SELECT 1 FROM TenantInvite WHERE TokenHash = ?", token))

        val listed = org.admin.get("/t/${org.slug}/Invites").json()
        val only = listed.jsonArray.single().jsonObject
        assertEquals("Active", only.getValue("status").jsonPrimitive.content)
        assertEquals(0, only.getValue("uses").jsonPrimitive.int)
        assertFalse(only.containsKey("token"))
    }

    @Test
    fun `What will not do for a link is refused`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirUnit = other.addTeam("Theirs")

        val responses =
            listOf(
                org.admin.postJson("/t/${org.slug}/Invites", """{"expiresInDays":0}"""),
                org.admin.postJson("/t/${org.slug}/Invites", """{"expiresInDays":31}"""),
                org.admin.postJson("/t/${org.slug}/Invites", """{"maxUses":0}"""),
                org.admin.postJson("/t/${org.slug}/Invites", """{"maxUses":101}"""),
                org.admin.postJson("/t/${org.slug}/Invites", """{"role":"Owner"}"""),
                org.admin.postJson("/t/${org.slug}/Invites", """{"unitId":"$theirUnit"}"""),
            )

        assertEquals(setOf(HttpStatusCode.BadRequest), responses.map { it.status }.toSet())
        assertEquals(0L, factory.db.count("SELECT COUNT(*) FROM TenantInvite WHERE TenantId = ?", org.tenantId))
    }

    @Test
    fun `An organisation can only have so many links going and ones that have stopped do not count`(): Unit = runBlocking {
        val org = factory.createOrg()
        val made = mutableListOf<UUID>()
        for (i in 0 until 20) {
            made += invite(org.admin, org.slug).first
        }

        val over = org.admin.postJson("/t/${org.slug}/Invites", "{}")
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.bodyAsText().contains("invite-limit"))

        assertTrue(org.admin.deleteIt("/t/${org.slug}/Invites/${made[0]}").status.value in 200..299)
        factory.db.execute("UPDATE TenantInvite SET ExpiresAt = ? WHERE Id = ?", Instant.now().minus(1, ChronoUnit.DAYS), made[1])
        factory.db.execute("UPDATE TenantInvite SET Uses = MaxUses WHERE Id = ?", made[2])

        for (i in 0 until 3) {
            invite(org.admin, org.slug)
        }

        org.admin.postJson("/t/${org.slug}/Invites", "{}").assertStatus(HttpStatusCode.Forbidden)
        // Another organisation has its own
        val other = factory.createOrg()
        invite(other.admin, other.slug)
    }

    @Test
    fun `Only admins manage links`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val (id, _) = invite(org.admin, org.slug)

        val responses =
            listOf(
                member.get("/t/${org.slug}/Invites"),
                member.postJson("/t/${org.slug}/Invites", "{}"),
                member.deleteIt("/t/${org.slug}/Invites/$id"),
            )

        assertEquals(setOf(HttpStatusCode.Forbidden), responses.map { it.status }.toSet())
        assertNull(stored(id).revokedAt)
        assertEquals(1L, factory.db.count("SELECT COUNT(*) FROM TenantInvite WHERE TenantId = ?", org.tenantId))
    }

    @Test
    fun `A link that is revoked stops working and another organisations cannot be`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val (theirs, _) = invite(other.admin, other.slug)
        val person = newPerson()

        suspend fun preview(): HttpResponse = person.get("/Invites/$token")
        preview().assertStatus(HttpStatusCode.OK)

        org.admin.deleteIt("/t/${org.slug}/Invites/$id").assertStatus(HttpStatusCode.NoContent)
        val revokedAt = stored(id).revokedAt
        org.admin.deleteIt("/t/${org.slug}/Invites/$id").assertStatus(HttpStatusCode.NoContent)
        assertEquals(revokedAt, stored(id).revokedAt)

        preview().assertStatus(HttpStatusCode.NotFound)
        person.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.NotFound)
        org.admin.deleteIt("/t/${org.slug}/Invites/$theirs").assertStatus(HttpStatusCode.NotFound)
        assertNull(stored(theirs).revokedAt)
        assertEquals(0L, membersNamed(org.tenantId, "New Person"))
    }

    @Test
    fun `Somebody signed in can see where a link leads and a link that does not work is not found whatever is wrong with it`() = runBlocking {
        val org = factory.createOrg(orgName = "Alpha Company")
        val person = newPerson()
        val (_, good) = invite(org.admin, org.slug)
        val (expired, expiredToken) = invite(org.admin, org.slug)
        val (usedUp, usedUpToken) = invite(org.admin, org.slug, """{"maxUses":1}""")
        val (_, suspendedToken) = invite(org.admin, org.slug)
        factory.db.execute("UPDATE TenantInvite SET ExpiresAt = ? WHERE Id = ?", Instant.now().minus(1, ChronoUnit.MINUTES), expired)
        factory.db.execute("UPDATE TenantInvite SET Uses = 1 WHERE Id = ?", usedUp)

        val preview = person.get("/Invites/$good")
        preview.assertStatus(HttpStatusCode.OK)
        val body = preview.json()
        assertEquals("Alpha Company", body.string("organizationName"))
        assertTrue(body.jsonObject.getValue("requiresApproval").jsonPrimitive.boolean)

        factory.db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", TenantStatus.Suspended, org.tenantId)
        val bodies = mutableListOf<String>()
        for (token in listOf(expiredToken, usedUpToken, suspendedToken, "not-a-token", "a".repeat(43))) {
            val response = person.get("/Invites/$token")
            response.assertStatus(HttpStatusCode.NotFound)
            bodies += response.bodyAsText()
        }

        assertEquals(1, bodies.distinct().size)
        val nobody = factory.createClient()
        nobody.get("/Invites/$good").assertStatus(HttpStatusCode.Unauthorized)
        nobody.postJson("/Invites/$good/Accept", "{}").assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Joining waits for an admin by default and then they are let in`() = runBlocking {
        val org = factory.createOrg()
        val unit = org.addTeam("Alpha")
        val (id, token) = invite(org.admin, org.slug, """{"unitId":"$unit"}""")
        val person = newPerson("Joiner")

        val accepted = person.postJson("/Invites/$token/Accept", "{}")

        accepted.assertStatus(HttpStatusCode.OK)
        val body = accepted.json()
        assertEquals(org.slug, body.string("slug"))
        assertEquals("Pending", body.string("status"))
        assertEquals(1, stored(id).uses)
        // Not in yet
        val waiting = person.get("/t/${org.slug}")
        waiting.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(waiting.bodyAsText().contains("pending"))
        val me = person.get("/Me").json()
        assertEquals("Pending", me.jsonObject.getValue("memberships").jsonArray.single().jsonObject.getValue("status").jsonPrimitive.content)

        val members = org.admin.get("/t/${org.slug}/Members").json()
        val pending = members.jsonArray.single { it.string("status") == "Pending" }
        assertEquals("Joiner", pending.string("displayName"))
        assertEquals(unit.toString(), pending.string("unitId"))
        val approve =
            org.admin.putJson(
                "/t/${org.slug}/Members/${pending.string("id")}",
                """{"displayName":"Joiner","unitId":"$unit","role":"Member","notificationScope":"None","membership":"In"}""",
            )
        approve.assertStatus(HttpStatusCode.OK)

        person.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Without approval they are in at once with what the link says and the name they give`() = runBlocking {
        val org = factory.createOrg()
        setRequireApproval(org, false)
        val unit = org.addTeam("Alpha")
        val (_, token) = invite(org.admin, org.slug, """{"unitId":"$unit","role":"Admin"}""")
        val plain = newPerson("Plain Name")
        val named = newPerson("Plain Name")

        val first = plain.postJson("/Invites/$token/Accept", "{}")
        val second = named.postJson("/Invites/$token/Accept", """{"displayName":" Chosen Name "}""")

        assertEquals("Active", first.json().string("status"))
        second.json()
        val members = factory.db.select(TenantMembers, "WHERE TenantId = ? AND UserId IS NOT NULL AND DisplayName <> ?", org.tenantId, "Founder")
        assertEquals(setOf("Plain Name", "Chosen Name"), members.map { it.displayName }.toSet())
        assertEquals(2, members.size)
        assertTrue(members.all { it.role == MemberRole.Admin && it.unitId == unit && it.status == MemberStatus.Active })
        plain.get("/t/${org.slug}/Settings").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Joining again changes nothing and uses nothing and does not put someone who is in back to waiting`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val person = newPerson()
        person.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.OK)
        val memberId = factory.db.queryOne("SELECT Id FROM TenantMember WHERE TenantId = ? AND DisplayName = ?", org.tenantId, "New Person") { it.uuid(1) }!!
        org.admin
            .putJson("/t/${org.slug}/Members/$memberId", """{"displayName":"New Person","role":"Member","notificationScope":"None","membership":"In"}""")
            .assertStatus(HttpStatusCode.OK)

        val again = person.postJson("/Invites/$token/Accept", "{}")

        again.assertStatus(HttpStatusCode.OK)
        assertEquals("Active", again.json().string("status"))
        assertEquals(1, stored(id).uses)
        assertEquals(1L, membersNamed(org.tenantId, "New Person"))
        // Even when the link has since been revoked, they are still told where they stand
        org.admin.deleteIt("/t/${org.slug}/Invites/$id").assertStatus(HttpStatusCode.NoContent)
        person.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Somebody an admin removed cannot come back with a link`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val (gone, _) = org.addMember("Gone", status = app.bookaspace.fbs.members.MemberStatus.Removed)

        val response = gone.postJson("/Invites/$token/Accept", "{}")

        response.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(response.bodyAsText().contains("removed"))
        assertEquals(0, stored(id).uses)
        gone.get("/t/${org.slug}").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `A link lets in no more people than it allows even when they join at the same moment`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug, """{"maxUses":3}""")
        val people = (0 until 10).map { newPerson("Person $it") }

        val statuses =
            coroutineScope { people.map { p -> async(Dispatchers.IO) { p.postJson("/Invites/$token/Accept", "{}") } }.awaitAll() }.map { it.status }

        assertEquals(3, statuses.count { it == HttpStatusCode.OK })
        assertEquals(7, statuses.count { it == HttpStatusCode.NotFound })
        assertEquals(3, stored(id).uses)
        assertEquals(3L, factory.db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ? AND DisplayName LIKE 'Person%'", org.tenantId))
    }

    @Test
    fun `The same person joining at the same moment is one member and one use`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val person = newPerson("Eager")

        val statuses =
            coroutineScope { (0 until 6).map { async(Dispatchers.IO) { person.postJson("/Invites/$token/Accept", "{}") } }.awaitAll() }.map { it.status }.distinct()

        assertEquals(listOf(HttpStatusCode.OK), statuses)
        assertEquals(1L, membersNamed(org.tenantId, "Eager"))
        assertEquals(1, stored(id).uses)
    }

    @Test
    fun `A link only leads to its own organisation`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (_, token) = invite(org.admin, org.slug)
        val person = newPerson("Traveller")

        person.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.OK)

        assertEquals(1L, membersNamed(org.tenantId, "Traveller"))
        assertEquals(0L, membersNamed(other.tenantId, "Traveller"))
        person.get("/t/${other.slug}").assertStatus(HttpStatusCode.NotFound)
    }
}
