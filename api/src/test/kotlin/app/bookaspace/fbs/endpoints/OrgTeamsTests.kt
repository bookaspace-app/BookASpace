package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.bookings.Booking
import app.bookaspace.fbs.members.MemberStatus
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The teams of an organisation: who can list them, and that only its admins change them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgTeamsTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun make(admin: HttpClient, slug: String, name: String): UUID {
        val response = admin.postJson("/t/$slug/Teams", """{"name":"$name"}""")
        response.assertStatus(HttpStatusCode.Created)
        return UUID.fromString(response.json().jsonObject.getValue("id").jsonPrimitive.content)
    }

    private fun names(teams: JsonElement): List<String> = teams.jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    private suspend fun teamCount(tenantId: UUID): Long = factory.repos.tenants.teamCount(tenantId)

    @Test
    fun `An admin makes renames and deletes teams and every member can list them`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()

        val design = make(org.admin, org.slug, " Design ")
        make(org.admin, org.slug, "Ops")
        val renamed = org.admin.putJson("/t/${org.slug}/Teams/$design", """{"name":"Design team"}""")

        renamed.assertStatus(HttpStatusCode.OK)
        val listed = member.get("/t/${org.slug}/Teams").json()
        assertEquals(listOf("Design team", "Ops"), names(listed).sorted())

        org.admin.deleteIt("/t/${org.slug}/Teams/$design").assertStatus(HttpStatusCode.NoContent)
        val after = member.get("/t/${org.slug}/Teams").json()
        assertEquals(listOf("Ops"), names(after))
    }

    @Test
    fun `A name that is empty or too long is refused`() = runBlocking {
        val org = factory.createOrg()

        org.admin.postJson("/t/${org.slug}/Teams", """{"name":"  "}""").assertStatus(HttpStatusCode.BadRequest)
        org.admin.postJson("/t/${org.slug}/Teams", """{"name":"${"x".repeat(101)}"}""").assertStatus(HttpStatusCode.BadRequest)
        assertEquals(0, teamCount(org.tenantId))
    }

    @Test
    fun `Two teams of an organisation cannot share a name but two organisations can`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        make(org.admin, org.slug, "Design")
        val ops = make(org.admin, org.slug, "Ops")

        val again = org.admin.postJson("/t/${org.slug}/Teams", """{"name":"Design"}""")
        val rename = org.admin.putJson("/t/${org.slug}/Teams/$ops", """{"name":"Design"}""")

        again.assertStatus(HttpStatusCode.Conflict)
        assertTrue(again.bodyAsText().contains("team-exists"))
        rename.assertStatus(HttpStatusCode.Conflict)
        assertEquals("Ops", factory.repos.tenants.findTeam(org.tenantId, ops)!!.name)
        other.admin.postJson("/t/${other.slug}/Teams", """{"name":"Design"}""").assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `A member who is not an admin cannot change teams`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val design = make(org.admin, org.slug, "Design")

        val create = member.postJson("/t/${org.slug}/Teams", """{"name":"Mine"}""")
        val rename = member.putJson("/t/${org.slug}/Teams/$design", """{"name":"Mine"}""")
        val delete = member.deleteIt("/t/${org.slug}/Teams/$design")

        assertEquals(setOf(HttpStatusCode.Forbidden), listOf(create, rename, delete).map { it.status }.toSet())
        assertEquals(listOf("Design"), factory.repos.tenants.teams(org.tenantId).map { it.name })
    }

    @Test
    fun `A team with people or bookings cannot be deleted and one without takes what referred to it with it`() = runBlocking {
        val org = factory.createOrg()
        val withPeople = make(org.admin, org.slug, "With people")
        val withBookings = make(org.admin, org.slug, "With bookings")
        val empty = make(org.admin, org.slug, "Empty")
        val (_, memberId) = org.addMember(teamId = withPeople)
        val (_, gone) = org.addMember("Left", status = MemberStatus.Removed, teamId = empty)
        val facilityId = org.addFacility("Hall", availableToAll = false, empty)
        val start = Instant.now().plus(1, ChronoUnit.DAYS)
        factory.repos.bookings.insert(
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = facilityId,
                startsAt = start,
                endsAt = start.plus(1, ChronoUnit.HOURS),
                title = "Lesson",
                bookedByMemberId = memberId,
                teamId = withBookings,
            ),
        )

        val people = org.admin.deleteIt("/t/${org.slug}/Teams/$withPeople")
        val bookings = org.admin.deleteIt("/t/${org.slug}/Teams/$withBookings")
        val none = org.admin.deleteIt("/t/${org.slug}/Teams/$empty")

        people.assertStatus(HttpStatusCode.Conflict)
        assertTrue(people.bodyAsText().contains("team-in-use"))
        bookings.assertStatus(HttpStatusCode.Conflict)
        none.assertStatus(HttpStatusCode.NoContent)
        assertNull(factory.repos.tenants.findTeam(org.tenantId, empty))
        assertEquals(emptySet(), factory.repos.facilities.find(org.tenantId, facilityId)!!.teamIds)
        assertNull(factory.repos.members.find(gone)!!.teamId)
        assertEquals(2, teamCount(org.tenantId))
    }

    @Test
    fun `What belongs to another organisation is not seen or changed`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        make(org.admin, org.slug, "Mine")
        val theirs = make(other.admin, other.slug, "Theirs")

        val listed = org.admin.get("/t/${org.slug}/Teams").json()
        // With the address of their own organisation and the ID of somebody else's team
        val rename = org.admin.putJson("/t/${org.slug}/Teams/$theirs", """{"name":"Taken"}""")
        val delete = org.admin.deleteIt("/t/${org.slug}/Teams/$theirs")
        // And the address of theirs, which they aren't in
        val direct = org.admin.deleteIt("/t/${other.slug}/Teams/$theirs")

        assertEquals(listOf("Mine"), names(listed))
        assertEquals(setOf(HttpStatusCode.NotFound), listOf(rename, delete, direct).map { it.status }.toSet())
        assertEquals("Theirs", factory.repos.tenants.findTeam(other.tenantId, theirs)!!.name)
    }
}
