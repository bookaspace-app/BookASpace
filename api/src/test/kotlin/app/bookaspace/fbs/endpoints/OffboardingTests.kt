package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.AuditEntries
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.tenancy.SuspensionOutcome
import app.bookaspace.fbs.tenancy.TenantSuspensions
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.TestOrg
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** An admin deleting their organisation: asked for, unusable from then, and taken back while it is still there. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OffboardingTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun delete(client: HttpClient, slug: String, confirm: String?): HttpResponse =
        client.postJson("/Tenants/$slug/Deletion", """{"confirm":${if (confirm == null) "null" else "\"" + confirm + "\""}}""")

    private suspend fun stored(org: TestOrg): Tenant = factory.db.find(Tenants, org.tenantId)!!

    private fun at(day: Int, hour: Int): String =
        LocalDate.now(ZoneOffset.UTC).plusDays(day.toLong()).atStartOfDay(ZoneOffset.UTC).plusHours(hour.toLong()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun booking(facilityId: UUID): String =
        """{"conduct":"Lesson","slots":[{"facilityId":"$facilityId","startDateTime":"${at(3, 2)}","endDateTime":"${at(3, 3)}"}]}"""

    private fun instant(element: JsonElement): Instant = OffsetDateTime.parse(element.jsonPrimitive.content).toInstant()

    private fun within(expected: Instant, actual: Instant, tolerance: Duration) =
        assertTrue(Duration.between(expected, actual).abs() <= tolerance, "$actual is not within $tolerance of $expected")

    private suspend fun membership(client: HttpClient, slug: String) =
        client.get("/Me").json().jsonObject.getValue("memberships").jsonArray.map { it.jsonObject }.single { it.getValue("tenantSlug").jsonPrimitive.content == slug }

    /**
     * What `SuspendCommand` of the migrator does with [TenantSuspensions] and the exit code it answers with (the migrator depends on the API, so the tests of the
     * API cannot reach it): 0 if it changed or was that way already, 1 otherwise.
     */
    private suspend fun suspendCommand(slug: String, suspended: Boolean): Int =
        when (TenantSuspensions(factory.db).set(slug, suspended)) {
            SuspensionOutcome.Changed -> 0
            SuspensionOutcome.AlreadyThatWay -> 0
            SuspensionOutcome.PendingDeletion -> 1
            else -> 1
        }

    @Test
    fun `An admin asks for it to be deleted and nobody can use it from then but nothing is lost`(): Unit = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val (admin2, _) = org.addMember("Second Admin", MemberRole.Admin)
        val hall = org.addFacility("Hall")
        assertTrue(org.admin.postJson("/t/${org.slug}/Bookings", booking(hall)).status.value in 200..299)
        val invite = org.admin.postJson("/t/${org.slug}/Invites", "{}").json().jsonObject
        val token = invite.getValue("token").jsonPrimitive.content
        val bookings = factory.db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ?", org.tenantId)
        val members = factory.db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ?", org.tenantId)

        val asked = delete(org.admin, org.slug, org.slug)

        asked.assertStatus(HttpStatusCode.OK)
        val deleteAfter = instant(asked.json().jsonObject.getValue("deleteAfter"))
        val now = Instant.now()
        assertTrue(deleteAfter >= now.plus(Duration.ofMinutes((29.9 * 24 * 60).toLong())) && deleteAfter <= now.plus(Duration.ofMinutes((30.1 * 24 * 60).toLong())))
        assertEquals(TenantStatus.PendingDeletion, stored(org).status)
        within(deleteAfter, stored(org).deleteAfter!!, Duration.ofSeconds(1))

        // Nobody in it can use it, and they are told why
        for (client in listOf(org.admin, member, admin2)) {
            val response = client.get("/t/${org.slug}")
            response.assertStatus(HttpStatusCode.Forbidden)
            assertTrue(response.bodyAsText().contains("pending-deletion"))
        }

        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall)).assertStatus(HttpStatusCode.Forbidden)
        org.admin.get("/t/${org.slug}/Settings").assertStatus(HttpStatusCode.Forbidden)
        val newcomer = factory.clientFor(ClerkFbsApiFactory.newUserId())
        newcomer.get("/Invites/$token").assertStatus(HttpStatusCode.NotFound)
        newcomer.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.NotFound)

        // They are still told they are in it, and that it is to be deleted, and when, which is how they find out that it can be restored
        val me = membership(member, org.slug)
        assertEquals("PendingDeletion", me.getValue("tenantStatus").jsonPrimitive.content)
        within(deleteAfter, instant(me.getValue("deleteAfter")), Duration.ofSeconds(1))

        // Nothing is deleted, and it is written down
        assertEquals(bookings, factory.db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ?", org.tenantId))
        assertEquals(members, factory.db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ?", org.tenantId))
        val written = factory.db.select(AuditEntries, "WHERE TenantId = ? AND Action = ?", org.tenantId, "tenant.deletion_requested").single()
        assertNotNull(written.actorMemberId)
    }

    @Test
    fun `It has to be asked for by typing its address and only by an admin of it`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val (waiting, _) = org.addMember("Waiting Admin", MemberRole.Admin, MemberStatus.Pending)
        val (removed, _) = org.addMember("Removed Admin", MemberRole.Admin, MemberStatus.Removed)
        val stranger = factory.clientFor(ClerkFbsApiFactory.newUserId())
        val other = factory.createOrg()

        delete(org.admin, org.slug, null).assertStatus(HttpStatusCode.BadRequest)
        delete(org.admin, org.slug, "").assertStatus(HttpStatusCode.BadRequest)
        delete(org.admin, org.slug, "something-else").assertStatus(HttpStatusCode.BadRequest)
        delete(org.admin, org.slug, org.slug.uppercase()).assertStatus(HttpStatusCode.BadRequest)

        // Told there is no such organisation, as for one that isn't there
        for (client in listOf(member, waiting, removed, stranger, other.admin)) {
            delete(client, org.slug, org.slug).assertStatus(HttpStatusCode.NotFound)
        }

        delete(org.admin, "no-such-organisation", "no-such-organisation").assertStatus(HttpStatusCode.NotFound)
        val nobody = factory.createClient()
        assertNotEquals(HttpStatusCode.OK, delete(nobody, org.slug, org.slug).status)
        assertEquals(TenantStatus.Active, stored(org).status)
        assertNull(stored(org).deleteAfter)
        org.admin.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Any admin of it can restore it until it is deleted for good and it is as it was`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val (admin2, _) = org.addMember("Second Admin", MemberRole.Admin)
        val hall = org.addFacility("Hall")
        assertTrue(delete(org.admin, org.slug, org.slug).status.value in 200..299)

        // Somebody who is not an admin can't, and it isn't found for a stranger
        member.deleteIt("/Tenants/${org.slug}/Deletion").assertStatus(HttpStatusCode.NotFound)
        factory.clientFor(ClerkFbsApiFactory.newUserId()).deleteIt("/Tenants/${org.slug}/Deletion").assertStatus(HttpStatusCode.NotFound)
        assertEquals(TenantStatus.PendingDeletion, stored(org).status)

        // Even after the time is up, until it has been purged
        factory.db.execute("UPDATE Tenant SET DeleteAfter = ? WHERE Id = ?", Instant.now().minus(Duration.ofDays(1)), org.tenantId)
        admin2.deleteIt("/Tenants/${org.slug}/Deletion").assertStatus(HttpStatusCode.NoContent)

        assertEquals(TenantStatus.Active, stored(org).status)
        assertNull(stored(org).deleteAfter)
        member.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall)).assertStatus(HttpStatusCode.Created)
        val me = membership(member, org.slug)
        assertEquals("Active", me.getValue("tenantStatus").jsonPrimitive.content)
        assertTrue(me.getValue("deleteAfter") is JsonNull)

        // Written down, by who, and seen by the admins
        val history = org.admin.get("/t/${org.slug}/Audit").json().jsonArray.map { it.jsonObject.getValue("action").jsonPrimitive.content }
        assertTrue(history.contains("tenant.restored"))
        assertTrue(history.contains("tenant.deletion_requested"))

        // It isn't to be deleted now, so there is nothing to restore
        org.admin.deleteIt("/Tenants/${org.slug}/Deletion").assertStatus(HttpStatusCode.Conflict)
    }

    @Test
    fun `What is to be deleted or suspended cannot be asked to be deleted and is not suspended by whoever runs the system`() = runBlocking {
        val org = factory.createOrg()
        val suspended = factory.createOrg()
        suspendCommand(suspended.slug, true)

        delete(suspended.admin, suspended.slug, suspended.slug).assertStatus(HttpStatusCode.Conflict)
        assertEquals(TenantStatus.Suspended, stored(suspended).status)

        assertTrue(delete(org.admin, org.slug, org.slug).status.value in 200..299)
        val again = delete(org.admin, org.slug, org.slug)
        again.assertStatus(HttpStatusCode.Conflict)
        assertEquals(1L, factory.db.count("SELECT COUNT(*) FROM AuditEntry WHERE TenantId = ? AND Action = ?", org.tenantId, "tenant.deletion_requested"))

        // It is more than suspended, and is left as it is, with the time it has
        val before = stored(org).deleteAfter
        assertEquals(1, suspendCommand(org.slug, true))
        assertEquals(1, suspendCommand(org.slug, false))
        assertEquals(TenantStatus.PendingDeletion, stored(org).status)
        assertEquals(before, stored(org).deleteAfter)
    }
}
