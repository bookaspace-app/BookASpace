package app.bookaspace.endpoints

import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The members of an organisation, who they are, what they can do, and who is let in. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgMembersTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun stored(id: UUID): Member = factory.repos.members.find(id)!!

    private suspend fun memberCount(tenantId: UUID): Int = factory.repos.members.ofTenant(tenantId).size

    private fun quoted(value: String?): String = if (value == null) "null" else "\"" + value + "\""

    private fun body(
        name: String = "Someone",
        phone: String? = null,
        teamId: UUID? = null,
        role: String = "Member",
        scope: String = "None",
        membership: String = "In",
    ): String = """{"displayName":${quoted(name)},"phone":${quoted(phone)},"teamId":${quoted(teamId?.toString())},"role":"$role","notificationScope":"$scope","membership":"$membership"}"""

    private fun JsonElement.string(name: String): String? = jsonObject.getValue(name).let { if (it is JsonNull) null else it.jsonPrimitive.content }

    private fun JsonElement.id(): UUID = UUID.fromString(string("id"))

    @Test
    fun `An admin adds someone by phone number who belongs once they sign in`() = runBlocking {
        val org = factory.createOrg()
        val team = org.addTeam("Design team")

        val response = org.admin.postJson("/t/${org.slug}/members", body(" Sam Lee ", "9123 4567", team, "Member", "Team"))

        response.assertStatus(HttpStatusCode.Created)
        val member = response.json()
        assertEquals("Sam Lee", member.string("displayName"))
        assertEquals("+6591234567", member.string("phone"))
        assertEquals("Unclaimed", member.string("status"))
        assertEquals("false", member.string("hasAccount"))
        val stored = stored(member.id())
        assertEquals(team, stored.teamId)
        assertEquals(NotificationScope.Team, stored.notificationScope)
        assertNull(stored.accountId)
    }

    @ParameterizedTest
    @CsvSource("91234567,+6591234567", "'+65 9123-4567',+6591234567", "'0065 9123 4567',+6591234567", "'+44 20 7946 0958',+442079460958")
    fun `A phone number is kept in one form whichever way it was written`(typed: String, stored: String) = runBlocking {
        val org = factory.createOrg()

        val response = org.admin.postJson("/t/${org.slug}/members", body(phone = typed))

        response.assertStatus(HttpStatusCode.Created)
        assertEquals(stored, response.json().string("phone"))
    }

    @Test
    fun `What is not a phone number or has no name is refused`() = runBlocking {
        val org = factory.createOrg()

        for (phone in listOf("", "abc", "12", "+65 (9123", "65+91234567", "9123 4567 8901 2345 678")) {
            org.admin.postJson("/t/${org.slug}/members", body(phone = phone)).assertStatus(HttpStatusCode.BadRequest)
        }

        org.admin.postJson("/t/${org.slug}/members", body(name = " ", phone = "91234567")).assertStatus(HttpStatusCode.BadRequest)
        // Only the admin who made the organisation is in it
        assertEquals(1, memberCount(org.tenantId))
    }

    @Test
    fun `The same number written another way is a conflict even if they have left`() = runBlocking {
        val org = factory.createOrg()
        val first = org.admin.postJson("/t/${org.slug}/members", body("First", "91234567"))
        val id = first.json().id()

        val again = org.admin.postJson("/t/${org.slug}/members", body("Second", "+65 9123 4567"))
        org.admin.putJson("/t/${org.slug}/members/$id", body("First", "91234567", membership = "Removed")).assertStatus(HttpStatusCode.OK)
        val afterLeaving = org.admin.postJson("/t/${org.slug}/members", body("Second", "91234567"))

        again.assertStatus(HttpStatusCode.Conflict)
        assertTrue(again.bodyAsText().contains("phone-taken"))
        afterLeaving.assertStatus(HttpStatusCode.Conflict)
        // Another organisation can have them
        val other = factory.createOrg()
        other.admin.postJson("/t/${other.slug}/members", body("Second", "91234567")).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `Admins see everyone who belongs and those who have left only when asked`() = runBlocking {
        val org = factory.createOrg("Founder")
        org.addMember("Active")
        org.addMember("Waiting", status = MemberStatus.Pending)
        org.addMember("Gone", status = MemberStatus.Removed)
        org.admin.postJson("/t/${org.slug}/members", body("Unclaimed", "91234567"))

        val current = org.admin.get("/t/${org.slug}/members").json()
        val all = org.admin.get("/t/${org.slug}/members?includeRemoved=true").json()

        assertEquals(setOf("Active", "Founder", "Unclaimed", "Waiting"), current.jsonArray.map { it.string("displayName") }.toSet())
        assertEquals(4, current.jsonArray.size)
        assertEquals(5, all.jsonArray.size)
    }

    @Test
    fun `Someone waiting is let in or turned away and someone removed can be let back`() = runBlocking {
        val org = factory.createOrg()
        val (waiting, waitingId) = org.addMember("Waiting", status = MemberStatus.Pending)
        val (turnedAway, turnedAwayId) = org.addMember("Turned away", status = MemberStatus.Pending)
        waiting.get("/t/${org.slug}").assertStatus(HttpStatusCode.Forbidden)

        val approve = org.admin.putJson("/t/${org.slug}/members/$waitingId", body("Waiting"))
        val reject = org.admin.putJson("/t/${org.slug}/members/$turnedAwayId", body("Turned away", membership = "Removed"))

        approve.assertStatus(HttpStatusCode.OK)
        assertEquals("Active", approve.json().string("status"))
        waiting.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
        reject.assertStatus(HttpStatusCode.OK)
        turnedAway.get("/t/${org.slug}").assertStatus(HttpStatusCode.NotFound)

        val back = org.admin.putJson("/t/${org.slug}/members/$turnedAwayId", body("Turned away"))
        assertEquals("Active", back.json().string("status"))
        turnedAway.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Someone who has not signed in stays unclaimed when let back in and is found by their number`() = runBlocking {
        val org = factory.createOrg()
        val added = org.admin.postJson("/t/${org.slug}/members", body("Carried over", "91234567"))
        val id = added.json().id()
        org.admin.putJson("/t/${org.slug}/members/$id", body("Carried over", "91234567", membership = "Removed")).assertStatus(HttpStatusCode.OK)

        val back = org.admin.putJson("/t/${org.slug}/members/$id", body("Carried over", "91234567"))
        val noNumber = org.admin.putJson("/t/${org.slug}/members/$id", body("Carried over", null))

        assertEquals("Unclaimed", back.json().string("status"))
        noNumber.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(noNumber.bodyAsText().contains("phone-needed"))
        assertEquals("+6591234567", stored(id).phone)
    }

    @Test
    fun `An admin changes who a member is where they are and what they hear about`(): Unit = runBlocking {
        val org = factory.createOrg()
        val team = org.addTeam("Design team")
        val (_, id) = org.addMember("Before")

        val response = org.admin.putJson("/t/${org.slug}/members/$id", body("After", "+65 8123 4567", team, "Admin", "All"))

        response.assertStatus(HttpStatusCode.OK)
        val stored = stored(id)
        assertEquals("After", stored.displayName)
        assertEquals("+6581234567", stored.phone)
        assertEquals(team, stored.teamId)
        assertEquals(MemberRole.Admin, stored.role)
        assertEquals(NotificationScope.All, stored.notificationScope)
        assertEquals(MemberStatus.Active, stored.status)
        assertNotNull(stored.accountId)
    }

    @Test
    fun `The last admin cannot be made a member or removed but one of two can`() = runBlocking {
        val org = factory.createOrg("Founder")
        val founderId = factory.repos.members.ofTenant(org.tenantId).single().id

        val demote = org.admin.putJson("/t/${org.slug}/members/$founderId", body("Founder", role = "Member"))
        val leave = org.admin.putJson("/t/${org.slug}/members/$founderId", body("Founder", role = "Admin", membership = "Removed"))

        demote.assertStatus(HttpStatusCode.Conflict)
        assertTrue(demote.bodyAsText().contains("last-admin"))
        leave.assertStatus(HttpStatusCode.Conflict)
        assertEquals(MemberRole.Admin, stored(founderId).role)
        assertEquals(MemberStatus.Active, stored(founderId).status)

        val (second, secondId) = org.addMember("Second", MemberRole.Admin)
        org.admin.putJson("/t/${org.slug}/members/$founderId", body("Founder", role = "Member")).assertStatus(HttpStatusCode.OK)

        // Now they are not an admin any more, and the one who is can't follow them
        org.admin.get("/t/${org.slug}/members").assertStatus(HttpStatusCode.Forbidden)
        second.putJson("/t/${org.slug}/members/$secondId", body("Second", role = "Member")).assertStatus(HttpStatusCode.Conflict)
        second.putJson("/t/${org.slug}/members/$secondId", body("Second again", role = "Admin")).assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Two admins removing each other at the same moment leave one`() = runBlocking {
        // Each sees the other as an admin who is still there, unless whoever comes second waits for the first
        for (round in 0 until 10) {
            val org = factory.createOrg("First")
            val (second, secondId) = org.addMember("Second", MemberRole.Admin)
            val firstId = factory.repos.members.ofTenant(org.tenantId).single { it.displayName == "First" }.id

            val responses: List<HttpResponse> =
                coroutineScope {
                    listOf(
                        async(Dispatchers.IO) { org.admin.putJson("/t/${org.slug}/members/$secondId", body("Second", role = "Admin", membership = "Removed")) },
                        async(Dispatchers.IO) { second.putJson("/t/${org.slug}/members/$firstId", body("First", role = "Admin", membership = "Removed")) },
                    ).awaitAll()
                }
            val statuses = responses.map { it.status }

            assertEquals(1, factory.repos.members.ofTenant(org.tenantId).count { it.role == MemberRole.Admin && it.status == MemberStatus.Active }, "round $round")
            assertEquals(1, statuses.count { it == HttpStatusCode.OK }, "round $round: $statuses")
        }
    }

    /** Makes [change] to a member while [request], which was let in before it, waits for them; and gives back what the request was answered with. */
    private suspend fun overtaking(id: UUID, change: (Member) -> Member, request: suspend () -> HttpResponse): HttpResponse {
        val members = factory.repos.members
        val answer =
            factory.repos.db.transaction {
                members.save(change(members.lock(stored(id).tenantId, id)!!))
                // Not in this transaction, which is the one it has to wait for
                val asked = CoroutineScope(Dispatchers.IO).async { request() }
                withTimeout(20.seconds) {
                    while (exec("SELECT COUNT(*) FROM information_schema.tidb_trx WHERE state = 'LockWaiting' AND db = DATABASE()") {
                            it.next()
                            it.getInt(1)
                        } == 0
                    ) {
                        delay(20)
                    }
                }
                asked
            }
        return answer.await()
    }

    @Test
    fun `Changing your own name does not undo what an admin changed at the same moment`() = runBlocking {
        val org = factory.createOrg()
        val (demoted, demotedId) = org.addMember("Demoted", MemberRole.Admin)
        val (removed, removedId) = org.addMember("Removed", MemberRole.Admin)
        val rename = """{"displayName":"New name"}"""

        val first = overtaking(demotedId, { it.copy(role = MemberRole.Member) }) { demoted.putJson("/t/${org.slug}/me", rename) }
        val second = overtaking(removedId, { it.copy(status = MemberStatus.Removed) }) { removed.putJson("/t/${org.slug}/me", rename) }

        first.assertStatus(HttpStatusCode.OK)
        assertEquals("Member", first.json().string("role"))
        assertEquals("New name" to MemberRole.Member, stored(demotedId).let { it.displayName to it.role })
        second.assertStatus(HttpStatusCode.NotFound)
        assertEquals("Removed" to MemberStatus.Removed, stored(removedId).let { it.displayName to it.status })
    }

    @Test
    fun `An admin who is removed while making a change cannot let themselves back in`() = runBlocking {
        val org = factory.createOrg()
        val (admin, id) = org.addMember("Removed", MemberRole.Admin)

        val response = overtaking(id, { it.copy(status = MemberStatus.Removed) }) { admin.putJson("/t/${org.slug}/members/$id", body("Back", role = "Admin")) }

        response.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(response.bodyAsText().contains("admin-only"))
        assertEquals(MemberStatus.Removed, stored(id).status)
    }

    @Test
    fun `A team of another organisation or a member of one is not reachable`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirTeam = other.addTeam("Theirs")
        val (_, mine) = org.addMember("Mine")
        val (_, theirs) = other.addMember("Theirs")

        val addWithTeam = org.admin.postJson("/t/${org.slug}/members", body("New", "91234567", theirTeam))
        val moveToTeam = org.admin.putJson("/t/${org.slug}/members/$mine", body("Mine", teamId = theirTeam))
        val changeTheirs = org.admin.putJson("/t/${org.slug}/members/$theirs", body("Taken over", role = "Admin"))
        val listed = org.admin.get("/t/${org.slug}/members").json()

        addWithTeam.assertStatus(HttpStatusCode.BadRequest)
        moveToTeam.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(moveToTeam.bodyAsText().contains("team-unknown"))
        changeTheirs.assertStatus(HttpStatusCode.NotFound)
        assertEquals("Theirs", stored(theirs).displayName)
        assertNull(stored(mine).teamId)
        assertEquals(setOf("Founder", "Mine"), listed.jsonArray.map { it.string("displayName") }.toSet())
        assertEquals(2, listed.jsonArray.size)
    }

    @Test
    fun `Only admins manage members`() = runBlocking {
        val org = factory.createOrg()
        val (member, memberId) = org.addMember()

        val responses =
            listOf(
                member.get("/t/${org.slug}/members"),
                member.postJson("/t/${org.slug}/members", body(phone = "91234567")),
                // Including making themselves an admin
                member.putJson("/t/${org.slug}/members/$memberId", body("A Member", role = "Admin")),
            )

        assertEquals(setOf(HttpStatusCode.Forbidden), responses.map { it.status }.toSet())
        assertEquals(MemberRole.Member, stored(memberId).role)
        assertEquals(2, memberCount(org.tenantId))
    }
}
