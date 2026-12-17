package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.legacy.*
import app.bookaspace.fbs.data.legacy.AuditEntries
import app.bookaspace.fbs.data.entities.AuditEntry
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.BookingCalendarEvent
import app.bookaspace.fbs.data.legacy.BookingCalendarEvents
import app.bookaspace.fbs.data.legacy.Bookings
import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.legacy.CalendarConnections
import app.bookaspace.fbs.data.legacy.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.FacilityUnitAccess
import app.bookaspace.fbs.data.legacy.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.LoginOtp
import app.bookaspace.fbs.data.legacy.LoginOtps
import app.bookaspace.fbs.data.entities.MemberClaimToken
import app.bookaspace.fbs.data.legacy.MemberClaimTokens
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.legacy.OutboxMessages
import app.bookaspace.fbs.data.entities.OutboxStatus
import app.bookaspace.fbs.data.legacy.RosterEntries
import app.bookaspace.fbs.data.entities.RosterEntry
import app.bookaspace.fbs.data.legacy.Tables
import app.bookaspace.fbs.data.entities.TelegramLink
import app.bookaspace.fbs.data.legacy.TelegramLinks
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantInvite
import app.bookaspace.fbs.data.legacy.TenantInvites
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.legacy.Tenants
import app.bookaspace.fbs.data.legacy.Units
import app.bookaspace.fbs.data.entities.UserAccount
import app.bookaspace.fbs.data.legacy.UserAccounts
import app.bookaspace.fbs.testing.TestDatabase
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/** That every entity goes into its table and comes back as it was, and what the helpers on [Database] do with them. */
class EntityTests {
    private fun id() = UUID.randomUUID()

    /** A whole second, as a `datetime` keeps. */
    private val sec = Instant.parse("2026-05-06T07:08:09Z")

    /** With microseconds, as a `datetime(6)` keeps. */
    private val micro = Instant.parse("2026-05-06T07:08:09.123456Z")

    /** Every column filled in. */
    private fun full(): List<Pair<Table<Any>, Any>> {
        @Suppress("UNCHECKED_CAST")
        fun <E : Any> Table<E>.with(entity: E) = (this as Table<Any>) to (entity as Any)
        return listOf(
            AuditEntries.with(AuditEntry(id(), id(), id(), "facility.created", "facility", id(), "Made it", micro)),
            Bookings.with(
                Booking(id(), id(), id(), sec, sec.plusSeconds(3600), "Lesson", "Bring water", "3SG Tan", "+6598765432", id(), id(), id(), id(), 7, sec, sec.plusSeconds(1), sec.plusSeconds(2), id())
            ),
            BookingCalendarEvents.with(BookingCalendarEvent(id(), id(), "cal@group.calendar.google.com", "abcdef", 3, sec)),
            CalendarConnections.with(CalendarConnection(id(), id(), "cal", CalendarConnectionStatus.Pending, "Why", "hash", sec, sec)),
            Facilities.with(Facility(id(), id(), "Field", "Outdoor", true)),
            FacilityUnitAccesses.with(FacilityUnitAccess(id(), id(), id(), id())),
            LoginOtps.with(LoginOtp(id(), "+6591234567", "hash", sec)),
            MemberClaimTokens.with(MemberClaimToken(id(), id(), id(), "hash", micro, sec)),
            OutboxMessages.with(OutboxMessage(id(), id(), "telegram.booking", """{"a":"é\n\"quoted\""}""", OutboxStatus.Dead, 4, micro, micro, id(), micro, micro, "boom")),
            RosterEntries.with(RosterEntry(id(), id(), "Name", "Unit 1", "+6591234567")),
            TelegramLinks.with(TelegramLink(id(), id(), "12345", sec, "hash", micro)),
            Tenants.with(Tenant(id(), "slug", "Name", "Europe/London", "44", 15, TenantStatus.PendingDeletion, sec, false, true, id(), sec)),
            TenantInvites.with(TenantInvite(id(), id(), "hash", MemberRole.Admin, id(), sec, 5, 2, sec, id(), sec)),
            TenantMembers.with(TenantMember(id(), id(), id(), "Name", "+6591234567", id(), MemberRole.Admin, NotificationScope.All, MemberStatus.Unclaimed, "999", sec)),
            Units.with(OrgUnit(id(), id(), "Alpha")),
            UserAccounts.with(UserAccount(id(), "user_123", "Name", "a@b.example", sec, sec)),
        )
    }

    /** Only what is not null. */
    private fun minimal(): List<Pair<Table<Any>, Any>> {
        @Suppress("UNCHECKED_CAST")
        fun <E : Any> Table<E>.with(entity: E) = (this as Table<Any>) to (entity as Any)
        // Not the defaults that are the time now, whose fractions of a second the table would round
        return listOf(
            AuditEntries.with(AuditEntry(id(), id(), action = "a", summary = "s", at = micro)),
            Bookings.with(Booking(id(), id(), id(), sec, sec, "c", bookedByMemberId = id(), createdAt = sec, updatedAt = sec)),
            BookingCalendarEvents.with(BookingCalendarEvent(id(), id(), "c", "e", 1, sec)),
            CalendarConnections.with(CalendarConnection(id(), id(), "c", createdAt = sec)),
            Facilities.with(Facility(id(), id(), "n")),
            FacilityUnitAccesses.with(FacilityUnitAccess(id(), id(), id(), id())),
            LoginOtps.with(LoginOtp(id(), "p", "h", sec)),
            MemberClaimTokens.with(MemberClaimToken(id(), id(), id(), "h", micro)),
            OutboxMessages.with(OutboxMessage(id(), id(), "t", "{}", nextAttemptAt = micro, createdAt = micro)),
            RosterEntries.with(RosterEntry(id(), id(), "n", phone = "p")),
            TelegramLinks.with(TelegramLink(id(), id())),
            Tenants.with(Tenant(id(), "s", "n", createdAt = sec)),
            TenantInvites.with(TenantInvite(id(), id(), "h", expiresAt = sec, maxUses = 1, createdByMemberId = id(), createdAt = sec)),
            TenantMembers.with(TenantMember(id(), id(), displayName = "n", createdAt = sec)),
            Units.with(OrgUnit(id(), id(), "n")),
            UserAccounts.with(UserAccount(id(), "c", createdAt = sec)),
        )
    }

    private suspend fun withDatabase(block: suspend (Database) -> Unit) {
        TestDatabase.create(withSchema = true).use { block(it.connect()) }
    }

    @Test
    fun `The samples cover every table`() {
        assertEquals(Tables.all.map { it.tableName }.sorted(), full().map { it.first.tableName }.sorted())
        assertEquals(Tables.all.map { it.tableName }.sorted(), minimal().map { it.first.tableName }.sorted())
    }

    @Test
    fun `Every entity goes into its table and comes back the same, with every column set and with only what is not null`() = runBlocking {
        withDatabase { db ->
            for ((table, entity) in full() + minimal()) {
                db.insert(table, entity)
                assertEquals(entity, db.find(table, table.primaryKey.valueOf(entity)!!), "table ${table.tableName}")
                assertEquals(listOf(entity), db.select(table, "WHERE ${table.primaryKey.sql} = ?", table.primaryKey.valueOf(entity)), "table ${table.tableName}")
            }
        }
    }

    @Test
    fun `Every column of every table has a column in the entity and the reverse, found by the round trip being complete`() {
        // The samples set every property, so a column that is not read or not written would make the round trip above differ.
        // What is checked here is that nothing is declared twice or has a name that is not one SQL can have unquoted by accident
        for (table in Tables.all) {
            assertEquals(table.columns.size, table.columns.map { it.name.lowercase() }.toSet().size, table.tableName)
            assertTrue(table.primaryKey in table.columns)
            assertTrue(table.columns.count { it.isPrimaryKey } == 1)
            for (index in table.indexes) assertTrue(index.columns.all { it.column in table.columns }, "${table.tableName}.${index.name}")
        }
    }

    @Test
    fun `Update changes every column but the key, and says how many rows it matched`() = runBlocking {
        withDatabase { db ->
            val tenant = Tenant(id(), "slug", "Name", createdAt = sec)
            db.insert(Tenants, tenant)

            val changed = tenant.copy(name = "New", status = TenantStatus.Suspended, deleteAfter = sec, requireApproval = false)

            assertEquals(1, db.update(Tenants, changed))
            assertEquals(changed, db.find(Tenants, tenant.id))
            // Matched and not changed: the same again still counts, as C#'s Updateable did
            assertEquals(1, db.update(Tenants, changed))
            assertEquals(0, db.update(Tenants, changed.copy(id = id())))
        }
    }

    @Test
    fun `Delete, find and select`() = runBlocking {
        withDatabase { db ->
            val tenantId = id()
            val facilities = listOf("B", "A", "C").map { Facility(id(), tenantId, it) }
            db.insertAll(Facilities, facilities)

            assertEquals(listOf("A", "B", "C"), db.select(Facilities, "WHERE TenantId = ? ORDER BY Name", tenantId).map { it.name })
            assertEquals("B", db.selectOne(Facilities, "WHERE TenantId = ? AND Name = ?", tenantId, "B")!!.name)
            assertNull(db.selectOne(Facilities, "WHERE Name = ?", "Z"))
            assertEquals(3, db.select(Facilities).size)
            assertEquals(1, db.delete(Facilities, facilities[0].id))
            assertEquals(0, db.delete(Facilities, facilities[0].id))
            assertNull(db.find(Facilities, facilities[0].id))
            assertEquals(2, db.select(Facilities, "WHERE Id IN (?)", facilities.map { it.id }).size)
        }
    }

    @Test
    fun `A batch is all or nothing`() = runBlocking {
        withDatabase { db ->
            val tenantId = id()
            db.insert(Facilities, Facility(id(), tenantId, "Taken"))

            val failure = runCatching { db.insertAll(Facilities, listOf(Facility(id(), tenantId, "New"), Facility(id(), tenantId, "Taken"))) }.exceptionOrNull()

            assertTrue(failure != null && failure.isDuplicate(), "$failure")
            assertEquals(1, db.count("SELECT COUNT(*) FROM Facility"))

            db.insertAll(Facilities, (1..1200).map { Facility(id(), tenantId, "F$it") })
            assertEquals(1201, db.count("SELECT COUNT(*) FROM Facility"))
            db.executeBatch("UPDATE Facility SET AvailableToAll = ? WHERE Name = ?", listOf(listOf(true, "F1"), listOf(true, "F2")))
            assertEquals(2, db.count("SELECT COUNT(*) FROM Facility WHERE AvailableToAll = ?", true))
            db.insertAll(Facilities, emptyList())
        }
    }

    @Test
    fun `Named parameters, lists and the group column`() = runBlocking {
        withDatabase { db ->
            val tenantId = id()
            val f = Facility(id(), tenantId, "Field", group = "Outdoor")
            db.insert(Facilities, f)

            val named =
                db.queryOne("SELECT ${Facilities.columnList("f")} FROM Facility f WHERE f.TenantId = :tenant AND f.${Facilities.group.sql} IN (:groups)", mapOf("tenant" to tenantId, "groups" to listOf("Outdoor", "Indoor"))) {
                    Facilities.read(it)
                }

            assertEquals(f, named)
            assertEquals("`Group`", Facilities.group.sql)
            assertEquals("`Facility`.`Group`", Facilities.group.qualified())
            assertEquals(1, db.execute("UPDATE Facility SET Name = :name WHERE Id = :id", mapOf("name" to "Pitch", "id" to f.id)))
            assertTrue(db.exists("SELECT 1 FROM Facility WHERE Name = ?", "Pitch"))
            assertTrue(!db.exists("SELECT 1 FROM Facility WHERE Name = ?", "Field"))
            assertEquals(1, db.count("SELECT COUNT(*) FROM Facility WHERE TenantId = :t", mapOf("t" to tenantId)))
        }
    }

    @Test
    fun `A null where there should be none is an error and not a default`() = runBlocking {
        withDatabase { db ->
            db.insert(Facilities, Facility(id(), id(), "Field"))

            assertFailsWith<IllegalStateException> { db.query("SELECT `Group` FROM Facility") { it.string("Group") } }
            assertEquals(listOf<String?>(null), db.query("SELECT `Group` FROM Facility") { it.stringOrNull("Group") })
            assertFailsWith<IllegalStateException> { db.query("SELECT NULL AS a") { it.uuid("a") } }
        }
    }

    @Test
    fun `A stored value that is not a member of the enum is an error`() = runBlocking {
        withDatabase { db ->
            val tenant = Tenant(id(), "slug", "Name", createdAt = sec)
            db.insert(Tenants, tenant)
            db.execute("UPDATE Tenant SET Status = 99")

            val failure = assertFailsWith<IllegalStateException> { db.find(Tenants, tenant.id) }
            assertTrue("99" in failure.message!!)
        }
    }

    @Test
    fun `Enums are stored as the numbers they have in C#`() = runBlocking {
        withDatabase { db ->
            db.insert(Tenants, Tenant(id(), "slug", "Name", status = TenantStatus.PendingDeletion, createdAt = sec))
            db.insert(TenantMembers, TenantMember(id(), id(), displayName = "n", role = MemberRole.Admin, notificationScope = NotificationScope.All, status = MemberStatus.Removed, createdAt = sec))
            db.insert(OutboxMessages, OutboxMessage(id(), id(), "t", "{}", status = OutboxStatus.Skipped, nextAttemptAt = micro, createdAt = micro))
            db.insert(CalendarConnections, CalendarConnection(id(), id(), "c", status = CalendarConnectionStatus.Pending, createdAt = sec))

            assertEquals(3, db.queryOne("SELECT Status FROM Tenant") { it.int(1) })
            assertEquals(listOf(2, 2, 4), db.queryOne("SELECT Role, NotificationScope, Status FROM TenantMember") { listOf(it.int(1), it.int(2), it.int(3)) })
            assertEquals(4, db.queryOne("SELECT Status FROM OutboxMessage") { it.int(1) })
            assertEquals(4, db.queryOne("SELECT Status FROM CalendarConnection") { it.int(1) })
            assertEquals(listOf(0, 1, 2), NotificationScope.entries.map { it.value })
            assertEquals(listOf(1, 2, 3, 4), MemberStatus.entries.map { it.value })
            assertEquals(listOf(1, 2, 3, 4), CalendarConnectionStatus.entries.map { it.value })
            assertEquals(listOf(1, 2, 3, 4), OutboxStatus.entries.map { it.value })
            assertEquals(listOf(1, 2, 3), TenantStatus.entries.map { it.value })
            assertEquals(listOf(1, 2), MemberRole.entries.map { it.value })
        }
    }

    @Test
    fun `Enums that the C# writes as names are written as them in JSON`() {
        assertEquals("\"PendingDeletion\"", Json.encodeToString(TenantStatus.serializer(), TenantStatus.PendingDeletion))
        assertEquals("\"Admin\"", Json.encodeToString(MemberRole.serializer(), MemberRole.Admin))
        assertEquals("\"None\"", Json.encodeToString(NotificationScope.serializer(), NotificationScope.None))
        assertEquals("\"Unclaimed\"", Json.encodeToString(MemberStatus.serializer(), MemberStatus.Unclaimed))
        assertEquals("\"Pending\"", Json.encodeToString(CalendarConnectionStatus.serializer(), CalendarConnectionStatus.Pending))
        assertEquals(CalendarConnectionStatus.Failed, Json.decodeFromString(CalendarConnectionStatus.serializer(), "\"Failed\""))
    }

    @Test
    fun `The defaults of the entities are those of the C# classes`() {
        val tenant = Tenant(id(), "s", "n")

        assertEquals("Asia/Singapore", tenant.timeZone)
        assertEquals("65", tenant.defaultCountryCode)
        assertEquals(30, tenant.slotMinutes)
        assertEquals(TenantStatus.Active, tenant.status)
        assertTrue(tenant.requireApproval)
        assertTrue(!tenant.legacyClaimEnabled)
        assertEquals(1, Booking(id(), id(), id(), sec, sec, "c", bookedByMemberId = id()).revision)
        val member = TenantMember(id(), id(), displayName = "n")
        assertEquals(MemberRole.Member, member.role)
        assertEquals(NotificationScope.None, member.notificationScope)
        assertEquals(MemberStatus.Active, member.status)
        assertEquals(OutboxStatus.Pending, OutboxMessage(id(), id(), "t", "{}").status)
        assertEquals(CalendarConnectionStatus.Active, CalendarConnection(id(), id(), "c").status)
        assertEquals(MemberRole.Member, TenantInvite(id(), id(), "h", expiresAt = sec, maxUses = 1, createdByMemberId = id()).role)
    }
}
