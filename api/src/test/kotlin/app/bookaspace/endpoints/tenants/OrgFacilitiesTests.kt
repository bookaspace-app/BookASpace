package app.bookaspace.endpoints.tenants

import app.bookaspace.bookings.Booking
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.TestOrg
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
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
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The facilities of an organisation, and which teams can book them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgFacilitiesTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun make(admin: HttpClient, slug: String, body: String): UUID {
        val response = admin.postJson("/t/$slug/Facilities", body)
        response.assertStatus(HttpStatusCode.Created)
        return response.id()
    }

    private suspend fun accessOf(org: TestOrg, facilityId: UUID): List<UUID> = factory.repos.facilities.find(org.tenantId, facilityId)?.teamIds?.toList().orEmpty()

    private suspend fun namesOf(tenantId: UUID): List<String> = factory.repos.facilities.ofTenant(tenantId).map { it.name }

    private suspend fun count(tenantId: UUID): Long = factory.repos.facilities.count(tenantId)

    private fun body(name: String, all: Boolean, teams: List<UUID> = emptyList(), category: String? = null, withCategory: Boolean = false) =
        if (withCategory) jsonOf("name" to name, "category" to category, "availableToAll" to all, "teamIds" to teams)
        else jsonOf("name" to name, "availableToAll" to all, "teamIds" to teams)

    @Test
    fun `An admin makes a facility that is open to everyone or to some teams`() = runBlocking {
        val org = factory.createOrg()
        val design = org.addTeam("Design")
        val support = org.addTeam("Support")

        val open = make(org.admin, org.slug, body("Main Hall", true, category = "Outdoor", withCategory = true))
        val limited = make(org.admin, org.slug, body(" Gym ", false, listOf(design, support, design)))

        val listed = org.admin.getJson("/t/${org.slug}/Facilities")
        val byName = listed.items().associateBy { it.str("name")!! }
        assertEquals(setOf("Gym", "Main Hall"), byName.keys)
        assertTrue(byName.getValue("Main Hall").bool("availableToAll"))
        assertEquals("Outdoor", byName.getValue("Main Hall").str("category"))
        assertEquals(setOf(design, support), byName.getValue("Gym").guids("teamIds").toSet())
        assertEquals(setOf(design, support), accessOf(org, limited).toSet())
        assertEquals(2, accessOf(org, limited).size)
        assertTrue(accessOf(org, open).isEmpty())
    }

    @Test
    fun `Changing a facility replaces who can book it`() = runBlocking {
        val org = factory.createOrg()
        val design = org.addTeam("Design")
        val support = org.addTeam("Support")
        val id = make(org.admin, org.slug, body("Gym", false, listOf(design)))

        val toBravo = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym 2", false, listOf(support), category = "Indoor", withCategory = true))
        toBravo.assertStatus(HttpStatusCode.OK)
        assertEquals(listOf(support), accessOf(org, id))

        val toAll = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym 2", true))
        toAll.assertStatus(HttpStatusCode.OK)
        val stored = factory.repos.facilities.find(org.tenantId, id)!!
        assertTrue(stored.isAvailableToAll)
        assertNull(stored.category)
        assertTrue(accessOf(org, id).isEmpty())
    }

    @Test
    fun `What will not do is refused and changes nothing`() = runBlocking {
        val org = factory.createOrg()
        val design = org.addTeam("Design")
        val id = make(org.admin, org.slug, body("Gym", false, listOf(design)))

        val noName = org.admin.postJson("/t/${org.slug}/Facilities", body(" ", true))
        val both = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym", true, listOf(design)))
        val duplicate = org.admin.postJson("/t/${org.slug}/Facilities", body("Gym", true))

        noName.assertStatus(HttpStatusCode.BadRequest)
        both.assertStatus(HttpStatusCode.BadRequest)
        duplicate.assertStatus(HttpStatusCode.Conflict)
        assertTrue(duplicate.text().contains("facility-exists"))
        assertEquals(1, count(org.tenantId))
        assertFalse(factory.repos.facilities.find(org.tenantId, id)!!.isAvailableToAll)
        assertEquals(listOf(design), accessOf(org, id))
    }

    @Test
    fun `A team of another organisation cannot be given access`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirs = other.addTeam("Theirs")
        val mine = org.addTeam("Mine")
        val id = make(org.admin, org.slug, body("Gym", false, listOf(mine)))

        val create = org.admin.postJson("/t/${org.slug}/Facilities", body("Hall", false, listOf(theirs)))
        val change = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym", false, listOf(mine, theirs)))

        create.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(create.text().contains("team-unknown"))
        change.assertStatus(HttpStatusCode.BadRequest)
        assertEquals(1, count(org.tenantId))
        assertEquals(listOf(mine), accessOf(org, id))
        assertFalse(factory.repos.facilities.ofTenant(org.tenantId).any { theirs in it.teamIds })
    }

    @Test
    fun `A facility nothing was booked on is deleted with who could book it and one that was is kept`() = runBlocking {
        val org = factory.createOrg()
        val design = org.addTeam("Design")
        val unused = make(org.admin, org.slug, body("Unused", false, listOf(design)))
        val used = make(org.admin, org.slug, body("Used", true))
        val (_, memberId) = org.addMember()
        // A booking that was cancelled is still one, as it is kept
        val yesterday = Instant.now().minus(1, ChronoUnit.DAYS)
        factory.repos.bookings.insert(
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = used,
                startsAt = yesterday,
                endsAt = yesterday.plus(1, ChronoUnit.HOURS),
                title = "Lesson",
                bookedByMemberId = memberId,
                cancelledAt = Instant.now(),
            ),
        )

        val keeps = org.admin.deleteIt("/t/${org.slug}/Facilities/$used")
        val goes = org.admin.deleteIt("/t/${org.slug}/Facilities/$unused")

        keeps.assertStatus(HttpStatusCode.Conflict)
        assertTrue(keeps.text().contains("facility-in-use"))
        goes.assertStatus(HttpStatusCode.NoContent)
        assertEquals(listOf("Used"), namesOf(org.tenantId))
        assertEquals(null, factory.repos.facilities.find(org.tenantId, unused))
    }

    @Test
    fun `Only admins manage facilities`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val id = make(org.admin, org.slug, body("Gym", true))
        val mine = body("Mine", true)

        val responses =
            listOf(
                member.get("/t/${org.slug}/Facilities"),
                member.postJson("/t/${org.slug}/Facilities", mine),
                member.putJson("/t/${org.slug}/Facilities/$id", mine),
                member.deleteIt("/t/${org.slug}/Facilities/$id"),
            )

        assertEquals(setOf(HttpStatusCode.Forbidden), responses.map { it.status }.toSet())
        assertEquals(listOf("Gym"), namesOf(org.tenantId))
    }

    @Test
    fun `A facility of another organisation is not seen or changed`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        make(org.admin, org.slug, body("Mine", true))
        val theirs = make(other.admin, other.slug, body("Theirs", true))

        val listed = org.admin.getJson("/t/${org.slug}/Facilities")
        val change = org.admin.putJson("/t/${org.slug}/Facilities/$theirs", body("Taken", true))
        val delete = org.admin.deleteIt("/t/${org.slug}/Facilities/$theirs")

        assertEquals(listOf("Mine"), listed.items().map { it.str("name") })
        change.assertStatus(HttpStatusCode.NotFound)
        delete.assertStatus(HttpStatusCode.NotFound)
        assertEquals("Theirs", factory.repos.facilities.find(other.tenantId, theirs)!!.name)
    }
}
