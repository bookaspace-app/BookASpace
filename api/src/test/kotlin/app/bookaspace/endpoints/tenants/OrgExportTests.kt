package app.bookaspace.endpoints.tenants

import app.bookaspace.bookings.Booking
import app.bookaspace.members.Invite
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.tenancy.InviteTokens
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.TestOrg
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.json
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.time.Instant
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
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun adminMemberId(org: TestOrg): UUID = factory.repos.members.findByAccount(org.tenantId, factory.accountIdOf(org.admin))!!.id

    /** A booking made the way the API makes one, arranged through the repository so this does not depend on the bookings endpoints. */
    private suspend fun book(org: TestOrg, bookedBy: UUID, facilityId: UUID, day: Long, title: String): UUID {
        val start = LocalDate.now(ZoneOffset.UTC).plusDays(day).atStartOfDay().toInstant(ZoneOffset.UTC).plus(2, ChronoUnit.HOURS)
        val id = UUID.randomUUID()
        factory.repos.bookings.insert(
            Booking(
                id = id, tenantId = org.tenantId, facilityId = facilityId, startsAt = start, endsAt = start.plus(1, ChronoUnit.HOURS), title = title, description = "Room 2",
                contactName = "Sam Contact", contactPhone = "+6591234567", bookedByMemberId = bookedBy,
            ),
        )
        return id
    }

    private suspend fun exports(org: TestOrg): Int = factory.repos.audit.recent(org.tenantId, 100).count { it.action == "tenant.exported" }

    @Test
    fun `An admin can download everything of their organisation and only theirs`() = runBlocking {
        val org = factory.createOrg(orgName = "Exported Org")
        val other = factory.createOrg(orgName = "Other Org")
        val team = org.addTeam("Design")
        val hall = org.addFacility("Hall", false, team)
        val (member, memberId) = org.addMember("A Member", teamId = team, phone = "+6590000003")
        org.addMember("Removed One", status = MemberStatus.Removed, phone = "+6590000004")
        val adminId = adminMemberId(org)
        val kept = book(org, memberId, hall, 3, "Kept")
        val cancelled = book(org, adminId, hall, 4, "Cancelled")
        val toCancel = factory.repos.bookings.find(org.tenantId, cancelled)!!
        factory.repos.bookings.save(toCancel.cancel(adminId, Instant.now()))
        val token = InviteTokens.generate()
        factory.repos.members.insertInvite(
            Invite(id = UUID.randomUUID(), tenantId = org.tenantId, tokenHash = InviteTokens.hash(token), expiresAt = Instant.now().plus(1, ChronoUnit.DAYS), maxUses = 1, createdByMemberId = adminId),
        )
        val elsewhere = other.addFacility("Elsewhere")
        book(other, adminMemberId(other), elsewhere, 5, "Somebody else's")
        other.addMember("Other Member", phone = "+6590000005")

        val response = org.admin.get("/t/${org.slug}/Export")

        response.assertStatus(HttpStatusCode.OK)
        val fileName = Regex("filename=\"?([^\";]*)\"?").find(response.headers["Content-Disposition"]!!)?.groupValues?.get(1)
        assertEquals("${org.slug}-data.json", fileName)
        val text = response.text()
        val body = Json.parseToJsonElement(text)
        assertEquals("Exported Org", body["organization"].str("name"))
        assertEquals(listOf("Design"), body["teams"].items().map { it.str("name") })
        val facility = body["facilities"].items().single()
        assertEquals("Hall", facility.str("name"))
        assertEquals(listOf(team), facility.guids("teamIds"))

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
        assertEquals("+6591234567", bookings.single { it.guid("id") == kept }.str("contactPhone"))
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
        assertEquals(0, exports(org))

        org.admin.get("/t/${org.slug}/Export").ensureSuccess()

        val written = factory.repos.audit.recent(org.tenantId, 100).single { it.action == "tenant.exported" }
        assertNotNull(written.actorMemberId)
        val history = org.admin.get("/t/${org.slug}/Export").json()["history"]
        assertTrue(history.items().any { it.str("action") == "tenant.exported" })
    }

    @Test
    fun `A copy of an organisation is limited for the person asking and needs it to be available`() = runBlocking {
        val org = factory.createOrg()
        repeat(5) { org.admin.get("/t/${org.slug}/Export").assertStatus(HttpStatusCode.OK) }

        org.admin.get("/t/${org.slug}/Export").assertStatus(HttpStatusCode.TooManyRequests)

        val suspended = factory.createOrg()
        factory.repos.tenants.save(factory.repos.tenants.find(suspended.tenantId)!!.copy(status = TenantStatus.Suspended))
        suspended.admin.get("/t/${suspended.slug}/Export").assertStatus(HttpStatusCode.Forbidden)
    }
}
