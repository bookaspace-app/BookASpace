package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.FacilityUnitAccess
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.MemberStatus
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

/** The units of an organisation: who can list them, and that only its admins change them. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgUnitsTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun make(admin: HttpClient, slug: String, name: String): UUID {
        val response = admin.postJson("/t/$slug/Units", """{"name":"$name"}""")
        response.assertStatus(HttpStatusCode.Created)
        return UUID.fromString(response.json().jsonObject.getValue("id").jsonPrimitive.content)
    }

    private fun names(units: JsonElement): List<String> = units.jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    private suspend fun unitCount(tenantId: UUID): Long = factory.db.count("SELECT COUNT(*) FROM Unit WHERE TenantId = ?", tenantId)

    @Test
    fun `An admin makes renames and deletes units and every member can list them`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()

        val alpha = make(org.admin, org.slug, " Alpha ")
        make(org.admin, org.slug, "Bravo")
        val renamed = org.admin.putJson("/t/${org.slug}/Units/$alpha", """{"name":"Alpha Company"}""")

        renamed.assertStatus(HttpStatusCode.OK)
        val listed = member.get("/t/${org.slug}/Units").json()
        assertEquals(listOf("Alpha Company", "Bravo"), names(listed).sorted())

        org.admin.deleteIt("/t/${org.slug}/Units/$alpha").assertStatus(HttpStatusCode.NoContent)
        val after = member.get("/t/${org.slug}/Units").json()
        assertEquals(listOf("Bravo"), names(after))
    }

    @Test
    fun `A name that is empty or too long is refused`() = runBlocking {
        val org = factory.createOrg()

        org.admin.postJson("/t/${org.slug}/Units", """{"name":"  "}""").assertStatus(HttpStatusCode.BadRequest)
        org.admin.postJson("/t/${org.slug}/Units", """{"name":"${"x".repeat(101)}"}""").assertStatus(HttpStatusCode.BadRequest)
        assertEquals(0, unitCount(org.tenantId))
    }

    @Test
    fun `Two units of an organisation cannot share a name but two organisations can`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        make(org.admin, org.slug, "Alpha")
        val bravo = make(org.admin, org.slug, "Bravo")

        val again = org.admin.postJson("/t/${org.slug}/Units", """{"name":"Alpha"}""")
        val rename = org.admin.putJson("/t/${org.slug}/Units/$bravo", """{"name":"Alpha"}""")

        again.assertStatus(HttpStatusCode.Conflict)
        assertTrue(again.bodyAsText().contains("unit-exists"))
        rename.assertStatus(HttpStatusCode.Conflict)
        assertEquals("Bravo", factory.db.queryOne("SELECT Name FROM Unit WHERE Id = ?", bravo) { it.string(1) })
        other.admin.postJson("/t/${other.slug}/Units", """{"name":"Alpha"}""").assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `A member who is not an admin cannot change units`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val alpha = make(org.admin, org.slug, "Alpha")

        val create = member.postJson("/t/${org.slug}/Units", """{"name":"Mine"}""")
        val rename = member.putJson("/t/${org.slug}/Units/$alpha", """{"name":"Mine"}""")
        val delete = member.deleteIt("/t/${org.slug}/Units/$alpha")

        assertEquals(setOf(HttpStatusCode.Forbidden), listOf(create, rename, delete).map { it.status }.toSet())
        assertEquals(listOf("Alpha"), factory.db.query("SELECT Name FROM Unit WHERE TenantId = ?", org.tenantId) { it.string(1) })
    }

    @Test
    fun `A unit with people or bookings cannot be deleted and one without takes what referred to it with it`() = runBlocking {
        val org = factory.createOrg()
        val withPeople = make(org.admin, org.slug, "With people")
        val withBookings = make(org.admin, org.slug, "With bookings")
        val empty = make(org.admin, org.slug, "Empty")
        val (_, memberId) = org.addMember(unitId = withPeople)
        val (_, gone) = org.addMember("Left", status = MemberStatus.Removed, unitId = empty)
        val facilityId = UUID.randomUUID()
        factory.db.insert(Facilities, Facility(id = facilityId, tenantId = org.tenantId, name = "Hall"))
        factory.db.insert(FacilityUnitAccesses, FacilityUnitAccess(id = UUID.randomUUID(), tenantId = org.tenantId, facilityId = facilityId, unitId = empty))
        factory.db.insert(
            Bookings,
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = facilityId,
                startUtc = Instant.now().plus(1, ChronoUnit.DAYS),
                endUtc = Instant.now().plus(1, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                conduct = "Lesson",
                bookedByMemberId = memberId,
                unitId = withBookings,
            ),
        )

        val people = org.admin.deleteIt("/t/${org.slug}/Units/$withPeople")
        val bookings = org.admin.deleteIt("/t/${org.slug}/Units/$withBookings")
        val none = org.admin.deleteIt("/t/${org.slug}/Units/$empty")

        people.assertStatus(HttpStatusCode.Conflict)
        assertTrue(people.bodyAsText().contains("unit-in-use"))
        bookings.assertStatus(HttpStatusCode.Conflict)
        none.assertStatus(HttpStatusCode.NoContent)
        assertFalse(factory.db.exists("SELECT 1 FROM Unit WHERE Id = ?", empty))
        assertFalse(factory.db.exists("SELECT 1 FROM FacilityUnitAccess WHERE UnitId = ?", empty))
        assertNull(factory.db.query("SELECT UnitId FROM TenantMember WHERE Id = ?", gone) { it.uuidOrNull(1) }.single())
        assertEquals(2, unitCount(org.tenantId))
    }

    @Test
    fun `What belongs to another organisation is not seen or changed`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        make(org.admin, org.slug, "Mine")
        val theirs = make(other.admin, other.slug, "Theirs")

        val listed = org.admin.get("/t/${org.slug}/Units").json()
        // With the address of their own organisation and the ID of somebody else's unit
        val rename = org.admin.putJson("/t/${org.slug}/Units/$theirs", """{"name":"Taken"}""")
        val delete = org.admin.deleteIt("/t/${org.slug}/Units/$theirs")
        // And the address of theirs, which they aren't in
        val direct = org.admin.deleteIt("/t/${other.slug}/Units/$theirs")

        assertEquals(listOf("Mine"), names(listed))
        assertEquals(setOf(HttpStatusCode.NotFound), listOf(rename, delete, direct).map { it.status }.toSet())
        assertEquals("Theirs", factory.db.queryOne("SELECT Name FROM Unit WHERE Id = ?", theirs) { it.string(1) })
    }
}
