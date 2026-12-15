package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.tenancy.InviteTokens
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * A copy of what is kept for the admins of an organisation (`Org/Export`). The tests of the person's own copy, `/Me/Export`, which are in the same C# class
 * (`ExportTests`), belong to the ClerkAccounts slice.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgExportTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun booking(facilityId: UUID, day: Long, conduct: String = "Lesson"): String {
        val start = LocalDate.now(ZoneOffset.UTC).plusDays(day).atStartOfDay().toInstant(ZoneOffset.UTC)
        return """{"conduct":"$conduct","description":"Room 2","pocName":"LTA Contact","pocPhone":"+6591234567","slots":[{"facilityId":"$facilityId","startDateTime":"${start.plus(2, ChronoUnit.HOURS)}","endDateTime":"${start.plus(3, ChronoUnit.HOURS)}"}]}"""
    }

    private suspend fun book(client: HttpClient, slug: String, facilityId: UUID, day: Long, conduct: String = "Lesson"): UUID {
        val response = client.postJson("/t/$slug/Bookings", booking(facilityId, day, conduct))
        response.assertStatus(HttpStatusCode.Created)
        return response.json().items().single().guid("id")
    }

    @Test
    fun `An admin can download everything of their organisation and only theirs`() = runBlocking {
        val org = factory.createOrg(orgName = "Exported Org")
        val other = factory.createOrg(orgName = "Other Org")
        val unit = org.addUnit("Alpha")
        val hall = org.addFacility("Hall", false, unit)
        val (member, memberId) = org.addMember("A Member", unitId = unit, phone = "+6590000003")
        org.addMember("Removed One", status = MemberStatus.Removed, phone = "+6590000004")
        val kept = book(member, org.slug, hall, 3, "Kept")
        val cancelled = book(org.admin, org.slug, hall, 4, "Cancelled")
        org.admin.deleteIt("/t/${org.slug}/Bookings/$cancelled").also { check(it.status.value in 200..299) }
        val invite = org.admin.postJson("/t/${org.slug}/Invites", "{}").json()
        val token = invite.str("token")!!
        val elsewhere = other.addFacility("Elsewhere")
        book(other.admin, other.slug, elsewhere, 5, "Somebody else's")
        other.addMember("Other Member", phone = "+6590000005")

        val response = org.admin.get("/t/${org.slug}/Export")

        response.assertStatus(HttpStatusCode.OK)
        val fileName = Regex("filename=\"?([^\";]*)\"?").find(response.headers["Content-Disposition"]!!)?.groupValues?.get(1)
        assertEquals("${org.slug}-data.json", fileName)
        val text = response.text()
        val body = Json.parseToJsonElement(text)
        assertEquals("Exported Org", body["organization"].str("name"))
        assertEquals(listOf("Alpha"), body["units"].items().map { it.str("name") })
        val facility = body["facilities"].items().single()
        assertEquals("Hall", facility.str("name"))
        assertEquals(listOf(unit), facility.guids("unitIds"))

        // Everybody in it, removed ones and phone numbers included
        val members = body["members"].items()
        assertEquals(setOf("A Member", "Removed One", "Founder"), members.map { it.str("displayName") }.toSet())
        assertEquals(3, members.size)
        assertEquals("+6590000003", members.single { it.guid("id") == memberId }.str("phone"))
        assertEquals("Removed", members.single { it.str("displayName") == "Removed One" }.str("status"))

        // Every booking, cancelled ones and who to contact included
        val bookings = body["bookings"].items()
        assertEquals(setOf(kept, cancelled), bookings.map { it.guid("id") }.toSet())
        assertEquals(2, bookings.size)
        assertEquals("+6591234567", bookings.single { it.guid("id") == kept }.str("pocPhone"))
        assertTrue((bookings.single { it.guid("id") == cancelled }["cancelledAt"] as JsonPrimitive).isString)

        // The links that were made, but not what could be used to join with
        assertEquals(1, body["invites"].items().size)
        assertFalse(text.contains(token))
        assertFalse(text.contains(InviteTokens.hash(token)))
        assertTrue(body["history"].items().isNotEmpty())

        // And nothing of another organisation
        assertFalse(text.contains("Somebody else's"))
        assertFalse(text.contains("Other Member"))
        assertFalse(text.contains("+6590000005"))
    }

    @Test
    fun `Only an admin of it can and taking a copy is written in its history`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (member, _) = org.addMember()
        val nobody = factory.createClient()

        member.get("/t/${org.slug}/Export").assertStatus(HttpStatusCode.Forbidden)
        other.admin.get("/t/${org.slug}/Export").assertStatus(HttpStatusCode.NotFound)
        assertNotEquals(HttpStatusCode.OK, nobody.get("/t/${org.slug}/Export").status)
        assertEquals(0, factory.db.count("SELECT COUNT(*) FROM AuditEntry WHERE TenantId = ? AND Action = ?", org.tenantId, "tenant.exported"))

        org.admin.get("/t/${org.slug}/Export").ensureSuccess()

        val written = factory.db.query("SELECT ActorMemberId FROM AuditEntry WHERE TenantId = ? AND Action = ?", org.tenantId, "tenant.exported") { it.uuidOrNull(1) }.single()
        assertNotNull(written)
        val history = org.admin.get("/t/${org.slug}/Export").json()["history"]
        assertTrue(history.items().any { it.str("action") == "tenant.exported" })
    }

    @Test
    fun `A copy of an organisation is limited for the person asking and needs it to be available`() = runBlocking {
        val org = factory.createOrg()
        repeat(5) { org.admin.get("/t/${org.slug}/Export").assertStatus(HttpStatusCode.OK) }

        org.admin.get("/t/${org.slug}/Export").assertStatus(HttpStatusCode.TooManyRequests)

        val suspended = factory.createOrg()
        factory.db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", TenantStatus.Suspended, suspended.tenantId)
        suspended.admin.get("/t/${suspended.slug}/Export").assertStatus(HttpStatusCode.Forbidden)
    }
}
