package app.bookaspace.migrator

import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingCalendarEvent
import app.bookaspace.legacy.RosterEntry
import app.bookaspace.members.Invite
import app.bookaspace.members.MemberClaimToken
import app.bookaspace.members.MemberStatus
import app.bookaspace.migrator.commands.PurgeTenantsCommand
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.tenancy.PurgeOutcome
import app.bookaspace.tenancy.TenantPurges
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.Tenants
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.TestOrg
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.lang.reflect.Modifier
import java.net.JarURLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.ColumnSet
import org.jetbrains.exposed.v1.core.ForeignKeyConstraint
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** An organisation that was asked to be deleted being deleted for good, with everything of it and nothing of anybody else's. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PurgeTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun purges() = TenantPurges(factory.repos)

    private fun command() = PurgeTenantsCommand(factory.repos)

    /** An organisation with its bookings and the account of whoever a claim token is for. */
    private class Filled(val org: TestOrg, val bookingIds: List<UUID>, val claimant: UUID)

    /** An organisation with one of everything that belongs to one. */
    private suspend fun filledOrg(name: String): Filled {
        val org = factory.createOrg(orgName = name)
        val repos = factory.repos
        val team = org.addTeam("Design")
        val hall = org.addFacility("Hall", false, team)
        val (_, memberId) = org.addMember("Member", teamId = team)
        org.addMember("Waiting", status = MemberStatus.Pending)
        org.addMember("Removed", status = MemberStatus.Removed)
        val now = Instant.now()
        val bookingIds =
            (3L..4L).map { day ->
                val start = now.plus(day, ChronoUnit.DAYS)
                UUID.randomUUID().also {
                    repos.bookings.insert(
                        Booking(id = it, tenantId = org.tenantId, facilityId = hall, startsAt = start, endsAt = start.plus(1, ChronoUnit.HOURS), title = "Lesson", bookedByMemberId = memberId),
                    )
                }
            }
        repos.members.insertInvite(Invite(id = UUID.randomUUID(), tenantId = org.tenantId, tokenHash = UUID.randomUUID().toString().replace("-", ""), expiresAt = now.plus(1, ChronoUnit.DAYS), maxUses = 1))
        repos.bookings.saveCalendarEvent(BookingCalendarEvent(bookingId = bookingIds[0], calendarId = "cal", eventId = "event", syncedRevision = 0))
        repos.tenants.saveCalendarConnection(CalendarConnection(tenantId = org.tenantId, calendarId = "cal"))
        repos.phoneSignIn.saveRosterEntry(RosterEntry(id = UUID.randomUUID(), tenantId = org.tenantId, name = "Rostered", phone = "+6590000009"))
        val claimant = factory.accountIdOf(org.admin)
        repos.members.saveClaimToken(
            MemberClaimToken(id = UUID.randomUUID(), accountId = claimant, tenantId = org.tenantId, tokenHash = UUID.randomUUID().toString().replace("-", ""), expiresAt = now.plus(1, ChronoUnit.HOURS)),
        )
        repos.outbox.add(OutboxMessage(id = UUID.randomUUID(), tenantId = org.tenantId, type = "test", payload = JsonObject(emptyMap())))
        return Filled(org, bookingIds, claimant)
    }

    /** How many of each thing belongs to the organisation, asked of the repositories. */
    private suspend fun owned(filled: Filled): Map<String, Int> {
        val repos = factory.repos
        val tenantId = filled.org.tenantId
        return mapOf(
            "audit_entries" to repos.audit.ofTenant(tenantId).size,
            "booking_calendar_events" to repos.bookings.calendarEvents(filled.bookingIds).size,
            "bookings" to repos.bookings.ofTenant(tenantId).size,
            "calendar_connections" to if (repos.tenants.calendarConnection(tenantId) == null) 0 else 1,
            "facility_teams" to repos.facilities.ofTenant(tenantId).sumOf { it.teamIds.size },
            "facilities" to repos.facilities.ofTenant(tenantId).size,
            "member_claim_tokens" to repos.members.claimTokens(filled.claimant, tenantId).size,
            "outbox_messages" to repos.outbox.forTenant(tenantId).size,
            "roster_entries" to repos.phoneSignIn.roster(tenantId).size,
            "invites" to repos.members.invites(tenantId).size,
            "members" to repos.members.ofTenant(tenantId).size,
            "teams" to repos.tenants.teams(tenantId).size,
        )
    }

    private suspend fun ask(org: TestOrg, due: Boolean) {
        org.admin.postJson("/Tenants/${org.slug}/Deletion", """{"confirm":"${org.slug}"}""").also {
            check(it.status.value in 200..299) { "Asking for the deletion failed: ${it.status}" }
        }
        if (due) {
            val tenant = factory.repos.tenants.find(org.tenantId)!!
            factory.repos.tenants.save(tenant.copy(deleteAfter = Instant.now().minus(1, ChronoUnit.MINUTES)))
        }
    }

    private suspend fun exists(org: TestOrg): Boolean = factory.repos.tenants.find(org.tenantId) != null

    /** Every table object of the application, found on the class path, so that a table added later is in it without anybody listing it. */
    private fun tableObjects(): List<Table> {
        val loader = Thread.currentThread().contextClassLoader
        val names = mutableSetOf<String>()
        for (url in loader.getResources("app/bookaspace").toList()) {
            when (url.protocol) {
                "file" -> {
                    val root = Path.of(url.toURI())
                    Files.walk(root).use { walk -> walk.filter { it.toString().endsWith(".class") }.forEach { names += "app.bookaspace." + root.relativize(it).toString().removeSuffix(".class").replace('/', '.') } }
                }
                "jar" -> (url.openConnection() as JarURLConnection).jarFile.entries().asSequence().map { it.name }.filter { it.startsWith("app/bookaspace/") && it.endsWith(".class") }
                    .forEach { names += it.removeSuffix(".class").replace('/', '.') }
            }
        }
        return names.sorted().mapNotNull { name ->
            val type = runCatching { Class.forName(name, false, loader) }.getOrNull() ?: return@mapNotNull null
            if (!Table::class.java.isAssignableFrom(type) || Modifier.isAbstract(type.modifiers)) return@mapNotNull null
            runCatching { type.getField("INSTANCE").get(null) as Table }.getOrNull()
        }
    }

    /** The references to follow from [table] to reach the organisations, or null when what is in it is not an organisation's. */
    private fun pathToTenants(table: Table, seen: Set<Table> = emptySet()): List<ForeignKeyConstraint>? {
        if (table == Tenants) return emptyList()
        val direct = table.foreignKeys.firstOrNull { it.targetTable == Tenants }
        if (direct != null) return listOf(direct)
        return table.foreignKeys.filter { it.targetTable !in seen }.firstNotNullOfOrNull { fk -> pathToTenants(fk.targetTable, seen + table)?.let { listOf(fk) + it } }
    }

    private suspend fun rowsOf(table: Table, tenantId: UUID): Long =
        factory.db.transaction {
            var source: ColumnSet = table
            for (fk in pathToTenants(table)!!) source = source.join(fk.targetTable, JoinType.INNER, fk.from.first(), fk.target.first())
            source.selectAll().where { Tenants.id eq tenantId }.count()
        }

    private suspend fun allRowsOf(table: Table): Long = factory.db.transaction { table.selectAll().count() }

    @Test
    fun `Everything with a reference to an organisation is deleted with it, whichever table it is in`() = runBlocking {
        val doomed = filledOrg("Everything")
        val tables = tableObjects().filter { pathToTenants(it) != null }
        assertTrue(tables.size >= 10, "The tables that belong to an organisation were not found: ${tables.map { it.tableName }}")

        // Each has a row of this organisation, or this proves nothing: a table added later has to be filled in filledOrg
        val owned = tables.associateWith { rowsOf(it, doomed.org.tenantId) }
        assertEquals(emptyList(), owned.filter { it.value == 0L }.keys.map { it.tableName })
        val before = tables.associateWith { allRowsOf(it) }
        ask(doomed.org, due = true)

        assertEquals(0, command().purge())

        // All of those rows are gone, and no others
        assertEquals(emptyList(), tables.filter { allRowsOf(it) != before.getValue(it) - owned.getValue(it) }.map { it.tableName })
    }

    @Test
    fun `An organisation that is due is deleted with everything of it and nothing of anybody elses`() = runBlocking {
        val doomed = filledOrg("Doomed")
        val kept = filledOrg("Kept")
        val pendingNotDue = filledOrg("Not Yet")
        val keptBefore = owned(kept)

        // Every kind of thing is there to be deleted, or this proves nothing
        val before = owned(doomed)
        assertEquals(emptyList(), before.filter { it.value == 0 }.keys.toList())
        ask(doomed.org, due = true)
        ask(pendingNotDue.org, due = false)
        val notDueBefore = owned(pendingNotDue)

        val due = purges().due(Instant.now())
        assertTrue(due.contains(doomed.org.slug))
        assertFalse(due.contains(pendingNotDue.org.slug))
        assertFalse(due.contains(kept.org.slug))
        assertEquals(0, command().purge())

        // Nothing of it is left, whatever the repository it is asked of
        assertFalse(exists(doomed.org))
        assertEquals(before.keys.associateWith { 0 }, owned(doomed))
        // Nothing else was touched
        assertTrue(exists(kept.org))
        assertTrue(exists(pendingNotDue.org))
        assertEquals(keptBefore, owned(kept))
        assertEquals(notDueBefore, owned(pendingNotDue))
        // People stay, and are told there is no such organisation
        assertNotEquals(null, factory.repos.accounts.find(doomed.claimant))
        doomed.org.admin.get("/t/${doomed.org.slug}").assertStatus(HttpStatusCode.NotFound)
        kept.org.admin.get("/t/${kept.org.slug}").assertStatus(HttpStatusCode.OK)
        val me = doomed.org.admin.get("/Me").json()
        assertFalse(me["memberships"].items().any { it.str("tenantSlug") == doomed.org.slug })
    }

    @Test
    fun `What is not to be deleted or not due is left and a dry run deletes nothing`() = runBlocking {
        val active = filledOrg("Active")
        val suspended = filledOrg("Suspended")
        factory.repos.tenants.save(factory.repos.tenants.find(suspended.org.tenantId)!!.copy(status = TenantStatus.Suspended))
        val notYet = filledOrg("Not Yet")
        ask(notYet.org, due = false)
        val dry = filledOrg("Dry")
        ask(dry.org, due = true)
        val restored = filledOrg("Restored")
        ask(restored.org, due = true)
        restored.org.admin.deleteIt("/Tenants/${restored.org.slug}/Deletion").also { check(it.status.value in 200..299) }

        for (filled in listOf(active, suspended, notYet, restored)) {
            val result = purges().purge(filled.org.slug, Instant.now(), early = false, dryRun = false)
            assertEquals(PurgeOutcome.NotDue, result.outcome)
            assertTrue(exists(filled.org))
            assertEquals(1, command().purge(filled.org.slug))
        }

        assertEquals(1, command().purge("no-such-organisation"))

        val before = owned(dry)
        val said = purges().purge(dry.org.slug, Instant.now(), early = false, dryRun = true)
        assertEquals(PurgeOutcome.Purged, said.outcome)
        assertEquals(before.getValue("bookings"), said.deleted.getValue("bookings"))
        assertEquals(before.getValue("members"), said.deleted.getValue("members"))
        assertEquals(1, said.deleted.getValue("tenants"))
        assertEquals(0, command().purge(dryRun = true))
        assertTrue(exists(dry.org))
        assertEquals(before, owned(dry))
    }

    @Test
    fun `One that is asked to be deleted can be deleted before it is due only by name and only if asked`() = runBlocking {
        val filled = filledOrg("Early")
        val notAsked = filledOrg("Not Asked")
        ask(filled.org, due = false)

        assertEquals(1, command().purge(filled.org.slug))
        assertTrue(exists(filled.org))
        // Not without saying which
        assertEquals(1, command().purge(early = true))
        assertTrue(exists(filled.org))
        // What an admin has not asked to be deleted is not, whatever is said
        assertEquals(1, command().purge(notAsked.org.slug, early = true))
        assertTrue(exists(notAsked.org))

        assertEquals(0, command().purge(filled.org.slug, early = true))

        assertFalse(exists(filled.org))
        assertEquals(owned(filled).keys.associateWith { 0 }, owned(filled))
    }

    @Test
    fun `Its address can be used again once it is gone and nobody from before is in it`() = runBlocking {
        val filled = filledOrg("Old")
        val org = filled.org
        ask(org, due = true)
        assertEquals(0, command().purge())

        // Taken until then, and free after
        val again = org.admin.postJson("/Tenants", jsonOf("name" to "New Org", "slug" to org.slug, "timeZone" to "Asia/Singapore"))
        again.assertStatus(HttpStatusCode.Created)
        val newOrgId = factory.repos.tenants.findBySlug(org.slug)!!.id
        assertNotEquals(org.tenantId, newOrgId)
        assertEquals(1, factory.repos.members.ofTenant(newOrgId).size)
        assertEquals(0, factory.repos.bookings.ofTenant(newOrgId).size)
        assertNull(factory.repos.tenants.find(org.tenantId))
    }
}
