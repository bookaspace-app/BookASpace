package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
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

/** The facilities of an organisation, and which units can book them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgFacilitiesTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun make(admin: HttpClient, slug: String, body: String): UUID {
        val response = admin.postJson("/t/$slug/Facilities", body)
        response.assertStatus(HttpStatusCode.Created)
        return response.id()
    }

    private suspend fun accessOf(facilityId: UUID): List<UUID> =
        factory.db.query("SELECT UnitId FROM FacilityUnitAccess WHERE FacilityId = ?", facilityId) { it.uuid(1) }

    private suspend fun namesOf(tenantId: UUID): List<String> = factory.db.query("SELECT Name FROM Facility WHERE TenantId = ?", tenantId) { it.string(1) }

    private suspend fun count(tenantId: UUID): Long = factory.db.count("SELECT COUNT(*) FROM Facility WHERE TenantId = ?", tenantId)

    private fun body(name: String, all: Boolean, units: List<UUID> = emptyList(), group: String? = null, withGroup: Boolean = false) =
        if (withGroup) jsonOf("name" to name, "group" to group, "availableToAll" to all, "unitIds" to units)
        else jsonOf("name" to name, "availableToAll" to all, "unitIds" to units)

    @Test
    fun `An admin makes a facility that is open to everyone or to some units`() = runBlocking {
        val org = factory.createOrg()
        val alpha = org.addUnit("Alpha")
        val bravo = org.addUnit("Bravo")

        val open = make(org.admin, org.slug, body("Parade Square", true, group = "Outdoor", withGroup = true))
        val limited = make(org.admin, org.slug, body(" Gym ", false, listOf(alpha, bravo, alpha)))

        val listed = org.admin.getJson("/t/${org.slug}/Facilities")
        val byName = listed.items().associateBy { it.str("name")!! }
        assertEquals(setOf("Gym", "Parade Square"), byName.keys)
        assertTrue(byName.getValue("Parade Square").bool("availableToAll"))
        assertEquals("Outdoor", byName.getValue("Parade Square").str("group"))
        assertEquals(setOf(alpha, bravo), byName.getValue("Gym").guids("unitIds").toSet())
        assertEquals(setOf(alpha, bravo), accessOf(limited).toSet())
        assertEquals(2, accessOf(limited).size)
        assertTrue(accessOf(open).isEmpty())
    }

    @Test
    fun `Changing a facility replaces who can book it`() = runBlocking {
        val org = factory.createOrg()
        val alpha = org.addUnit("Alpha")
        val bravo = org.addUnit("Bravo")
        val id = make(org.admin, org.slug, body("Gym", false, listOf(alpha)))

        val toBravo = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym 2", false, listOf(bravo), group = "Indoor", withGroup = true))
        toBravo.assertStatus(HttpStatusCode.OK)
        assertEquals(listOf(bravo), accessOf(id))

        val toAll = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym 2", true))
        toAll.assertStatus(HttpStatusCode.OK)
        val stored = factory.db.queryOne("SELECT AvailableToAll, `Group` FROM Facility WHERE Id = ?", id) { it.boolean(1) to it.stringOrNull(2) }!!
        assertTrue(stored.first)
        assertNull(stored.second)
        assertTrue(accessOf(id).isEmpty())
    }

    @Test
    fun `What will not do is refused and changes nothing`() = runBlocking {
        val org = factory.createOrg()
        val alpha = org.addUnit("Alpha")
        val id = make(org.admin, org.slug, body("Gym", false, listOf(alpha)))

        val noName = org.admin.postJson("/t/${org.slug}/Facilities", body(" ", true))
        val both = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym", true, listOf(alpha)))
        val duplicate = org.admin.postJson("/t/${org.slug}/Facilities", body("Gym", true))

        noName.assertStatus(HttpStatusCode.BadRequest)
        both.assertStatus(HttpStatusCode.BadRequest)
        duplicate.assertStatus(HttpStatusCode.Conflict)
        assertTrue(duplicate.text().contains("facility-exists"))
        assertEquals(1, count(org.tenantId))
        assertFalse(factory.db.queryOne("SELECT AvailableToAll FROM Facility WHERE Id = ?", id) { it.boolean(1) }!!)
        assertEquals(listOf(alpha), accessOf(id))
    }

    @Test
    fun `A unit of another organisation cannot be given access`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirs = other.addUnit("Theirs")
        val mine = org.addUnit("Mine")
        val id = make(org.admin, org.slug, body("Gym", false, listOf(mine)))

        val create = org.admin.postJson("/t/${org.slug}/Facilities", body("Hall", false, listOf(theirs)))
        val change = org.admin.putJson("/t/${org.slug}/Facilities/$id", body("Gym", false, listOf(mine, theirs)))

        create.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(create.text().contains("unit-unknown"))
        change.assertStatus(HttpStatusCode.BadRequest)
        assertEquals(1, count(org.tenantId))
        assertEquals(listOf(mine), accessOf(id))
        assertFalse(factory.db.exists("SELECT 1 FROM FacilityUnitAccess WHERE UnitId = ?", theirs))
    }

    @Test
    fun `A facility nothing was booked on is deleted with who could book it and one that was is kept`() = runBlocking {
        val org = factory.createOrg()
        val alpha = org.addUnit("Alpha")
        val unused = make(org.admin, org.slug, body("Unused", false, listOf(alpha)))
        val used = make(org.admin, org.slug, body("Used", true))
        val (_, memberId) = org.addMember()
        // A booking that was cancelled is still one, as it is kept
        val yesterday = Instant.now().minus(1, ChronoUnit.DAYS)
        factory.db.insert(
            Bookings,
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = used,
                startUtc = yesterday,
                endUtc = yesterday.plus(1, ChronoUnit.HOURS),
                conduct = "Lesson",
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
        assertFalse(factory.db.exists("SELECT 1 FROM FacilityUnitAccess WHERE FacilityId = ?", unused))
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
        assertEquals("Theirs", factory.db.queryOne("SELECT Name FROM Facility WHERE Id = ?", theirs) { it.string(1) })
    }
}
