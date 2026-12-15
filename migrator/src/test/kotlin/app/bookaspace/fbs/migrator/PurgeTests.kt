package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.data.entities.BookingCalendarEvent
import app.bookaspace.fbs.data.entities.BookingCalendarEvents
import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.data.entities.MemberClaimToken
import app.bookaspace.fbs.data.entities.MemberClaimTokens
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.RosterEntries
import app.bookaspace.fbs.data.entities.RosterEntry
import app.bookaspace.fbs.data.entities.Tables
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.migrator.commands.PurgeTenantsCommand
import app.bookaspace.fbs.tenancy.PurgeOutcome
import app.bookaspace.fbs.tenancy.TenantPurges
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.TestOrg
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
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
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** An organisation that was asked to be deleted being deleted for good, with everything of it and nothing of anybody else's. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PurgeTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun purges() = TenantPurges(factory.db)

    private fun command() = PurgeTenantsCommand(factory.db)

    private fun booking(facilityId: UUID, day: Long): String {
        val start = LocalDate.now(ZoneOffset.UTC).plusDays(day).atStartOfDay().toInstant(ZoneOffset.UTC)
        return """{"conduct":"Lesson","slots":[{"facilityId":"$facilityId","startDateTime":"${start.plus(2, ChronoUnit.HOURS)}","endDateTime":"${start.plus(3, ChronoUnit.HOURS)}"}]}"""
    }

    /** An organisation with one of everything that belongs to one, made mostly the way it would be. */
    private suspend fun filledOrg(name: String): TestOrg {
        val org = factory.createOrg(orgName = name)
        val unit = org.addUnit("Alpha")
        val hall = org.addFacility("Hall", false, unit)
        org.addMember("Member", unitId = unit)
        org.addMember("Waiting", status = MemberStatus.Pending)
        org.addMember("Removed", status = MemberStatus.Removed)
        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall, 3)).assertStatus(HttpStatusCode.Created)
        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall, 4)).assertStatus(HttpStatusCode.Created)
        org.admin.postJson("/t/${org.slug}/Invites", "{}").assertStatus(HttpStatusCode.Created)
        val bookingId = factory.db.queryOne("SELECT Id FROM Booking WHERE TenantId = ? LIMIT 1", org.tenantId) { it.uuid(1) }!!
        factory.db.insert(
            BookingCalendarEvents,
            BookingCalendarEvent(bookingId = bookingId, tenantId = org.tenantId, calendarId = "cal", eventId = "event", syncedRevision = 0),
        )
        factory.db.insert(CalendarConnections, CalendarConnection(id = UUID.randomUUID(), tenantId = org.tenantId, calendarId = "cal"))
        factory.db.insert(RosterEntries, RosterEntry(id = UUID.randomUUID(), tenantId = org.tenantId, name = "Rostered", phone = "+6590000009"))
        factory.db.insert(
            MemberClaimTokens,
            MemberClaimToken(
                id = UUID.randomUUID(),
                userId = UUID.randomUUID(),
                tenantId = org.tenantId,
                tokenHash = UUID.randomUUID().toString().replace("-", ""),
                expiresAt = Instant.now().plus(1, ChronoUnit.HOURS),
            ),
        )
        return org
    }

    /** How many of each thing belongs to the organisation. */
    private suspend fun owned(org: TestOrg): Map<String, Long> =
        TenantPurges.tenantOwned.associate { table ->
            table.tableName to factory.db.count("SELECT COUNT(*) FROM `${table.tableName}` WHERE `TenantId` = ?", org.tenantId)
        }

    private suspend fun ask(org: TestOrg, due: Boolean) {
        org.admin.postJson("/Tenants/${org.slug}/Deletion", """{"confirm":"${org.slug}"}""").also {
            check(it.status.value in 200..299) { "Asking for the deletion failed: ${it.status}" }
        }
        if (due) {
            factory.db.execute("UPDATE Tenant SET DeleteAfter = ? WHERE Id = ?", Instant.now().minus(1, ChronoUnit.MINUTES), org.tenantId)
        }
    }

    private suspend fun exists(org: TestOrg): Boolean = factory.db.exists("SELECT 1 FROM Tenant WHERE Id = ?", org.tenantId)

    @Test
    fun `Everything with a tenant id is deleted with the organisation`() = runBlocking {
        val owned = TenantPurges.tenantOwned.toSet()
        val withTenantId = Tables.all.filter { table -> table.columns.any { it.name == "TenantId" && !it.nullable } }

        assertEquals(emptyList(), withTenantId.filter { it !in owned }.map { it.tableName })
        assertEquals(emptyList(), owned.filter { it !in withTenantId }.map { it.tableName })
    }

    @Test
    fun `An organisation that is due is deleted with everything of it and nothing of anybody elses`() = runBlocking {
        val doomed = filledOrg("Doomed")
        val kept = filledOrg("Kept")
        val pendingNotDue = filledOrg("Not Yet")
        val founderAccount = factory.accountIdOf(doomed.admin)
        val keptBefore = owned(kept)

        // Every kind of thing is there to be deleted, or this proves nothing
        val before = owned(doomed)
        assertEquals(emptyList(), before.filter { it.value == 0L }.keys.toList())
        ask(doomed, due = true)
        ask(pendingNotDue, due = false)
        val notDueBefore = owned(pendingNotDue)

        val due = purges().due(Instant.now())
        assertTrue(due.contains(doomed.slug))
        assertFalse(due.contains(pendingNotDue.slug))
        assertFalse(due.contains(kept.slug))
        assertEquals(0, command().purge())

        assertFalse(exists(doomed))
        assertEquals(emptyList(), owned(doomed).filter { it.value != 0L }.keys.toList())
        // Nothing else was touched
        assertTrue(exists(kept))
        assertTrue(exists(pendingNotDue))
        assertEquals(keptBefore, owned(kept))
        assertEquals(notDueBefore, owned(pendingNotDue))
        // People stay, and are told there is no such organisation
        assertTrue(factory.db.exists("SELECT 1 FROM UserAccount WHERE Id = ?", founderAccount))
        doomed.admin.get("/t/${doomed.slug}").assertStatus(HttpStatusCode.NotFound)
        kept.admin.get("/t/${kept.slug}").assertStatus(HttpStatusCode.OK)
        val me = doomed.admin.get("/Me").json()
        assertFalse(me["memberships"].items().any { it.str("tenantSlug") == doomed.slug })
    }

    @Test
    fun `What is not to be deleted or not due is left and a dry run deletes nothing`() = runBlocking {
        val active = filledOrg("Active")
        val suspended = filledOrg("Suspended")
        factory.db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", TenantStatus.Suspended, suspended.tenantId)
        val notYet = filledOrg("Not Yet")
        ask(notYet, due = false)
        val dry = filledOrg("Dry")
        ask(dry, due = true)
        val restored = filledOrg("Restored")
        ask(restored, due = true)
        restored.admin.deleteIt("/Tenants/${restored.slug}/Deletion").also { check(it.status.value in 200..299) }

        for (org in listOf(active, suspended, notYet, restored)) {
            val result = purges().purge(org.slug, Instant.now(), early = false, dryRun = false)
            assertEquals(PurgeOutcome.NotDue, result.outcome)
            assertTrue(exists(org))
            assertEquals(1, command().purge(org.slug))
        }

        assertEquals(1, command().purge("no-such-organisation"))

        val before = owned(dry)
        val said = purges().purge(dry.slug, Instant.now(), early = false, dryRun = true)
        assertEquals(PurgeOutcome.Purged, said.outcome)
        assertEquals(before.getValue("Booking").toInt(), said.deleted.getValue("Booking"))
        assertEquals(before.getValue("TenantMember").toInt(), said.deleted.getValue("TenantMember"))
        assertEquals(1, said.deleted.getValue("Tenant"))
        assertEquals(0, command().purge(dryRun = true))
        assertTrue(exists(dry))
        assertEquals(before, owned(dry))
    }

    @Test
    fun `One that is asked to be deleted can be deleted before it is due only by name and only if asked`() = runBlocking {
        val org = filledOrg("Early")
        val notAsked = filledOrg("Not Asked")
        ask(org, due = false)

        assertEquals(1, command().purge(org.slug))
        assertTrue(exists(org))
        // Not without saying which
        assertEquals(1, command().purge(early = true))
        assertTrue(exists(org))
        // What an admin has not asked to be deleted is not, whatever is said
        assertEquals(1, command().purge(notAsked.slug, early = true))
        assertTrue(exists(notAsked))

        assertEquals(0, command().purge(org.slug, early = true))

        assertFalse(exists(org))
        assertEquals(emptyList(), owned(org).filter { it.value != 0L }.keys.toList())
    }

    @Test
    fun `Its address can be used again once it is gone and nobody from before is in it`() = runBlocking {
        val org = filledOrg("Old")
        ask(org, due = true)
        assertEquals(0, command().purge())

        // Taken until then, and free after
        val again = org.admin.postJson("/Tenants", jsonOf("name" to "New Org", "slug" to org.slug, "timeZone" to "Asia/Singapore"))
        again.assertStatus(HttpStatusCode.Created)
        val newOrgId = factory.db.queryOne("SELECT Id FROM Tenant WHERE Slug = ?", org.slug) { it.uuid(1) }!!
        assertNotEquals(org.tenantId, newOrgId)
        assertEquals(1, factory.db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ?", newOrgId))
        assertEquals(0, factory.db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ?", newOrgId))
    }
}
