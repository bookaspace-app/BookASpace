package app.bookaspace.endpoints

import app.bookaspace.members.Invite
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.TestOrg
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import app.bookaspace.tenants.TenantStatus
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
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun invite(admin: HttpClient, slug: String, body: String = "{}"): Pair<UUID, String> {
        val response = admin.postJson("/t/$slug/invites", body)
        response.assertStatus(HttpStatusCode.Created)
        val invite = response.json().jsonObject
        return UUID.fromString(invite.getValue("id").jsonPrimitive.content) to invite.getValue("token").jsonPrimitive.content
    }

    private fun newPerson(name: String? = "New Person"): HttpClient = factory.clientFor(ClerkApiFactory.newUserId(), name)

    private suspend fun stored(org: TestOrg, id: UUID): Invite = factory.repos.members.findInvite(org.tenantId, id)!!

    private suspend fun change(org: TestOrg, id: UUID, change: (Invite) -> Invite) = factory.repos.members.saveInvite(change(stored(org, id)))

    private suspend fun setRequireApproval(org: TestOrg, requireApproval: Boolean) =
        org.admin.putJson(
            "/t/${org.slug}/settings",
            """{"name":"Test Org","timeZone":"Asia/Singapore","defaultCountryCode":"65","slotMinutes":30,"requireApproval":$requireApproval}""",
        )

    private suspend fun membersNamed(tenantId: UUID, name: String): Int = factory.repos.members.ofTenant(tenantId).count { it.displayName == name }

    private fun JsonElement.string(name: String): String = jsonObject.getValue(name).jsonPrimitive.content

    @Test
    fun `An admin makes a link which is shown once and only a hash of it is kept`() = runBlocking {
        val org = factory.createOrg()
        val team = org.addTeam("Design team")

        val response = org.admin.postJson("/t/${org.slug}/invites", """{"teamId":"$team","expiresInDays":3,"maxUses":5}""")

        response.assertStatus(HttpStatusCode.Created)
        val made = response.json()
        val token = made.string("token")
        assertTrue(token.length >= 43)
        assertTrue(token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' })
        val stored = stored(org, UUID.fromString(made.string("id")))
        assertNotEquals(token, stored.tokenHash)
        assertEquals(64, stored.tokenHash.length)
        assertEquals(team, stored.teamId)
        assertEquals(5, stored.maxUses)
        assertTrue(stored.expiresAt > Instant.now().plus(Math.round(2.9 * 86400), ChronoUnit.SECONDS))
        assertTrue(stored.expiresAt < Instant.now().plus(Math.round(3.1 * 86400), ChronoUnit.SECONDS))
        assertEquals(MemberRole.Member, stored.role)
        // Nowhere in the database is the token itself
        assertFalse(factory.repos.members.invites(org.tenantId).any { it.tokenHash == token })

        val listed = org.admin.get("/t/${org.slug}/invites").json()
        val only = listed.jsonArray.single().jsonObject
        assertEquals("Active", only.getValue("status").jsonPrimitive.content)
        assertEquals(0, only.getValue("uses").jsonPrimitive.int)
        assertFalse(only.containsKey("token"))
    }

    @Test
    fun `What will not do for a link is refused`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirTeam = other.addTeam("Theirs")

        val responses =
            listOf(
                org.admin.postJson("/t/${org.slug}/invites", """{"expiresInDays":0}"""),
                org.admin.postJson("/t/${org.slug}/invites", """{"expiresInDays":31}"""),
                org.admin.postJson("/t/${org.slug}/invites", """{"maxUses":0}"""),
                org.admin.postJson("/t/${org.slug}/invites", """{"maxUses":101}"""),
                org.admin.postJson("/t/${org.slug}/invites", """{"role":"Owner"}"""),
                org.admin.postJson("/t/${org.slug}/invites", """{"teamId":"$theirTeam"}"""),
            )

        assertEquals(setOf(HttpStatusCode.BadRequest), responses.map { it.status }.toSet())
        assertEquals(0, factory.repos.members.invites(org.tenantId).size)
    }

    @Test
    fun `An organisation can only have so many links going and ones that have stopped do not count`(): Unit = runBlocking {
        val org = factory.createOrg()
        val made = mutableListOf<UUID>()
        for (i in 0 until 20) {
            made += invite(org.admin, org.slug).first
        }

        val over = org.admin.postJson("/t/${org.slug}/invites", "{}")
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.bodyAsText().contains("invite-limit"))

        assertTrue(org.admin.deleteIt("/t/${org.slug}/invites/${made[0]}").status.value in 200..299)
        change(org, made[1]) { it.copy(expiresAt = Instant.now().minus(1, ChronoUnit.DAYS)) }
        change(org, made[2]) { it.copy(uses = it.maxUses) }

        for (i in 0 until 3) {
            invite(org.admin, org.slug)
        }

        org.admin.postJson("/t/${org.slug}/invites", "{}").assertStatus(HttpStatusCode.Forbidden)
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
                member.get("/t/${org.slug}/invites"),
                member.postJson("/t/${org.slug}/invites", "{}"),
                member.deleteIt("/t/${org.slug}/invites/$id"),
            )

        assertEquals(setOf(HttpStatusCode.Forbidden), responses.map { it.status }.toSet())
        assertNull(stored(org, id).revokedAt)
        assertEquals(1, factory.repos.members.invites(org.tenantId).size)
    }

    @Test
    fun `A link that is revoked stops working and another organisations cannot be`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val (theirs, _) = invite(other.admin, other.slug)
        val person = newPerson()

        suspend fun preview(): HttpResponse = person.get("/invites/$token")
        preview().assertStatus(HttpStatusCode.OK)

        org.admin.deleteIt("/t/${org.slug}/invites/$id").assertStatus(HttpStatusCode.NoContent)
        val revokedAt = stored(org, id).revokedAt
        org.admin.deleteIt("/t/${org.slug}/invites/$id").assertStatus(HttpStatusCode.NoContent)
        assertEquals(revokedAt, stored(org, id).revokedAt)

        preview().assertStatus(HttpStatusCode.NotFound)
        person.postJson("/invites/$token/accept", "{}").assertStatus(HttpStatusCode.NotFound)
        org.admin.deleteIt("/t/${org.slug}/invites/$theirs").assertStatus(HttpStatusCode.NotFound)
        assertNull(stored(other, theirs).revokedAt)
        assertEquals(0, membersNamed(org.tenantId, "New Person"))
    }

    @Test
    fun `Somebody signed in can see where a link leads and a link that does not work is not found whatever is wrong with it`() = runBlocking {
        val org = factory.createOrg(orgName = "Acme Studio")
        val person = newPerson()
        val (_, good) = invite(org.admin, org.slug)
        val (expired, expiredToken) = invite(org.admin, org.slug)
        val (usedUp, usedUpToken) = invite(org.admin, org.slug, """{"maxUses":1}""")
        val (_, suspendedToken) = invite(org.admin, org.slug)
        change(org, expired) { it.copy(expiresAt = Instant.now().minus(1, ChronoUnit.MINUTES)) }
        change(org, usedUp) { it.copy(uses = 1) }

        val preview = person.get("/invites/$good")
        preview.assertStatus(HttpStatusCode.OK)
        val body = preview.json()
        assertEquals("Acme Studio", body.string("organizationName"))
        assertTrue(body.jsonObject.getValue("requiresApproval").jsonPrimitive.boolean)

        factory.repos.tenants.save(factory.repos.tenants.find(org.tenantId)!!.copy(status = TenantStatus.Suspended))
        val bodies = mutableListOf<String>()
        for (token in listOf(expiredToken, usedUpToken, suspendedToken, "not-a-token", "a".repeat(43))) {
            val response = person.get("/invites/$token")
            response.assertStatus(HttpStatusCode.NotFound)
            bodies += response.bodyAsText()
        }

        assertEquals(1, bodies.distinct().size)
        val nobody = factory.createClient()
        nobody.get("/invites/$good").assertStatus(HttpStatusCode.Unauthorized)
        nobody.postJson("/invites/$good/accept", "{}").assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Joining waits for an admin by default and then they are let in`() = runBlocking {
        val org = factory.createOrg()
        val team = org.addTeam("Design team")
        val (id, token) = invite(org.admin, org.slug, """{"teamId":"$team"}""")
        val person = newPerson("Joiner")

        val accepted = person.postJson("/invites/$token/accept", "{}")

        accepted.assertStatus(HttpStatusCode.OK)
        val body = accepted.json()
        assertEquals(org.slug, body.string("slug"))
        assertEquals("Pending", body.string("status"))
        assertEquals(1, stored(org, id).uses)
        // Not in yet
        val waiting = person.get("/t/${org.slug}")
        waiting.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(waiting.bodyAsText().contains("pending"))
        val me = person.get("/me").json()
        assertEquals("Pending", me.jsonObject.getValue("memberships").jsonArray.single().jsonObject.getValue("status").jsonPrimitive.content)

        val members = org.admin.get("/t/${org.slug}/members").json()
        val pending = members.jsonArray.single { it.string("status") == "Pending" }
        assertEquals("Joiner", pending.string("displayName"))
        assertEquals(team.toString(), pending.string("teamId"))
        val approve =
            org.admin.putJson(
                "/t/${org.slug}/members/${pending.string("id")}",
                """{"displayName":"Joiner","teamId":"$team","role":"Member","notificationScope":"None","membership":"In"}""",
            )
        approve.assertStatus(HttpStatusCode.OK)

        person.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Without approval they are in at once with what the link says and the name they give`() = runBlocking {
        val org = factory.createOrg()
        setRequireApproval(org, false)
        val team = org.addTeam("Design team")
        val (_, token) = invite(org.admin, org.slug, """{"teamId":"$team","role":"Admin"}""")
        val plain = newPerson("Plain Name")
        val named = newPerson("Plain Name")

        val first = plain.postJson("/invites/$token/accept", "{}")
        val second = named.postJson("/invites/$token/accept", """{"displayName":" Chosen Name "}""")

        assertEquals("Active", first.json().string("status"))
        second.json()
        val members = factory.repos.members.ofTenant(org.tenantId).filter { it.accountId != null && it.displayName != "Founder" }
        assertEquals(setOf("Plain Name", "Chosen Name"), members.map { it.displayName }.toSet())
        assertEquals(2, members.size)
        assertTrue(members.all { it.role == MemberRole.Admin && it.teamId == team && it.status == MemberStatus.Active })
        plain.get("/t/${org.slug}/settings").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Joining again changes nothing and uses nothing and does not put someone who is in back to waiting`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val person = newPerson()
        person.postJson("/invites/$token/accept", "{}").assertStatus(HttpStatusCode.OK)
        val memberId = factory.repos.members.ofTenant(org.tenantId).single { it.displayName == "New Person" }.id
        org.admin
            .putJson("/t/${org.slug}/members/$memberId", """{"displayName":"New Person","role":"Member","notificationScope":"None","membership":"In"}""")
            .assertStatus(HttpStatusCode.OK)

        val again = person.postJson("/invites/$token/accept", "{}")

        again.assertStatus(HttpStatusCode.OK)
        assertEquals("Active", again.json().string("status"))
        assertEquals(1, stored(org, id).uses)
        assertEquals(1, membersNamed(org.tenantId, "New Person"))
        // Even when the link has since been revoked, they are still told where they stand
        org.admin.deleteIt("/t/${org.slug}/invites/$id").assertStatus(HttpStatusCode.NoContent)
        person.postJson("/invites/$token/accept", "{}").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Somebody an admin removed cannot come back with a link`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val (gone, _) = org.addMember("Gone", status = MemberStatus.Removed)

        val response = gone.postJson("/invites/$token/accept", "{}")

        response.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(response.bodyAsText().contains("removed"))
        assertEquals(0, stored(org, id).uses)
        gone.get("/t/${org.slug}").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `A link lets in no more people than it allows even when they join at the same moment`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug, """{"maxUses":3}""")
        val people = (0 until 10).map { newPerson("Person $it") }

        val statuses =
            coroutineScope { people.map { p -> async(Dispatchers.IO) { p.postJson("/invites/$token/accept", "{}") } }.awaitAll() }.map { it.status }

        assertEquals(3, statuses.count { it == HttpStatusCode.OK })
        assertEquals(7, statuses.count { it == HttpStatusCode.NotFound })
        assertEquals(3, stored(org, id).uses)
        assertEquals(3, factory.repos.members.ofTenant(org.tenantId).count { it.displayName.startsWith("Person") })
    }

    @Test
    fun `The same person joining at the same moment is one member and one use`() = runBlocking {
        val org = factory.createOrg()
        val (id, token) = invite(org.admin, org.slug)
        val person = newPerson("Eager")

        val statuses =
            coroutineScope { (0 until 6).map { async(Dispatchers.IO) { person.postJson("/invites/$token/accept", "{}") } }.awaitAll() }.map { it.status }.distinct()

        assertEquals(listOf(HttpStatusCode.OK), statuses)
        assertEquals(1, membersNamed(org.tenantId, "Eager"))
        assertEquals(1, stored(org, id).uses)
    }

    @Test
    fun `A link only leads to its own organisation`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (_, token) = invite(org.admin, org.slug)
        val person = newPerson("Traveller")

        person.postJson("/invites/$token/accept", "{}").assertStatus(HttpStatusCode.OK)

        assertEquals(1, membersNamed(org.tenantId, "Traveller"))
        assertEquals(0, membersNamed(other.tenantId, "Traveller"))
        person.get("/t/${other.slug}").assertStatus(HttpStatusCode.NotFound)
    }
}
