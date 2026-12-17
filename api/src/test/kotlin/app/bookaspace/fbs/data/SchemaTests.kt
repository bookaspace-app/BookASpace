package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tables
import app.bookaspace.fbs.data.entities.toBooking
import app.bookaspace.fbs.testing.TestDatabase
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The tables, as the code declares them and as the database has them. */
class SchemaTests {
    private val tenantId = UUID.randomUUID()

    private suspend fun withDatabase(applySchema: Boolean = true, block: suspend (Database) -> Unit) {
        TestDatabase.create(withSchema = applySchema).use { block(it.connect()) }
    }

    @Test
    fun `Every entity is found and the ones that should not be are not`() {
        assertEquals(
            listOf("AuditEntry", "Booking", "BookingCalendarEvent", "CalendarConnection", "Facility", "FacilityUnitAccess", "LoginOtp", "MemberClaimToken", "OutboxMessage", "RosterEntry", "TelegramLink", "Tenant", "TenantInvite", "TenantMember", "Unit", "UserAccount"),
            Tables.all.map { it.tableName },
        )
    }

    /** The schema is what the C# migrator made on TiDB v8.5.8, kept in `reference-schema.sql`. */
    @Test
    fun `The schema that is created is exactly the schema the C# migrator created`() = runBlocking {
        val reference =
            checkNotNull(javaClass.classLoader.getResource("reference-schema.sql")) { "reference-schema.sql is a test resource" }
                .readText()
                .split(";")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .associateBy { Regex("CREATE TABLE `(\\w+)`").find(it)!!.groupValues[1] }
        assertEquals(Tables.all.map { it.tableName }.sorted(), reference.keys.sorted())

        withDatabase { db ->
            for (table in Tables.all) {
                val created = db.queryOne("SHOW CREATE TABLE `${table.tableName}`") { it.string(2) }!!
                assertEquals(whitespace(reference.getValue(table.tableName)), whitespace(created), "the table ${table.tableName}")
            }
        }
    }

    private fun whitespace(text: String) = text.trim().replace(Regex("\\s+"), " ")

    @Test
    fun `Creating the schema twice leaves what is there as it is`() = runBlocking {
        withDatabase { db ->
            Schema.createAll(db)

            assertEquals(emptyList(), Migration.pending(db))
        }
    }

    @Test
    fun `A database without the tables is reported as needing all of them`() = runBlocking {
        withDatabase(applySchema = false) { db ->
            val pending = Migration.pending(db)

            assertTrue(pending.isNotEmpty())
            assertEquals(Tables.all.size, pending.count { it.sql.startsWith("CREATE TABLE") })
            assertTrue(pending.none { it.destructive })
        }
    }

    @Test
    fun `Applying the schema leaves nothing to change`() = runBlocking {
        withDatabase { db -> assertEquals(emptyList(), Migration.pending(db)) }
    }

    @Test
    fun `Applying what is pending to an empty database makes the schema`() = runBlocking {
        withDatabase(applySchema = false) { db ->
            Migration.apply(db, Migration.pending(db))

            assertEquals(emptyList(), Migration.pending(db))
            assertEquals(emptyList(), Migration.problems(db))
        }
    }

    @Test
    fun `A column that is missing is added without being destructive`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE RosterEntry DROP COLUMN Unit")

            val pending = Migration.pending(db)

            assertTrue(pending.single().sql.contains("RosterEntry ADD Unit"))
            assertFalse(pending.any { it.destructive })

            Migration.apply(db, pending)
            assertEquals(emptyList(), Migration.pending(db))
        }
    }

    @Test
    fun `A column that has changed type or nullability is an update`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE Facility MODIFY COLUMN Name varchar(50) NOT NULL")
            db.execute("ALTER TABLE Facility MODIFY COLUMN `Group` varchar(100) NOT NULL")

            val pending = Migration.pending(db)

            assertEquals(2, pending.size)
            assertTrue(pending[0].sql.contains("MODIFY COLUMN `Name`") && pending[1].sql.contains("MODIFY COLUMN `Group`"))
            assertFalse(pending.any { it.destructive })
            Migration.apply(db, pending)
            assertEquals(emptyList(), Migration.pending(db))
        }
    }

    @Test
    fun `A column that is no longer in the table is a destructive change that is only applied when it is allowed`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE Facility ADD COLUMN Retired INT NULL")

            val pending = Migration.pending(db)

            assertTrue(pending.single().destructive)
            assertTrue(pending.single().sql.contains("Retired"))

            Migration.apply(db, pending, allowDestructive = false)
            assertTrue(Migration.pending(db).single().destructive)
            Migration.apply(db, pending, allowDestructive = true)
            assertEquals(emptyList(), Migration.pending(db))
        }
    }

    @Test
    fun `A dropped index is a difference and putting it back is not destructive`() = runBlocking {
        withDatabase { db ->
            db.execute("DROP INDEX UX_Facility_TenantId_Name ON Facility")

            val pending = Migration.pending(db)

            assertTrue(pending.single().sql.contains("UX_Facility_TenantId_Name") && pending.single().sql.contains("UNIQUE"))
            assertFalse(pending.any { it.destructive })

            Migration.apply(db, pending)

            assertEquals(emptyList(), Migration.pending(db))
        }
    }

    @Test
    fun `Two facilities in a tenant cannot share a name but two tenants can`() = runBlocking {
        withDatabase { db ->
            fun field(tenant: UUID) = Facility(UUID.randomUUID(), tenant, "Field")
            db.transaction { Facilities.insert(field(tenantId)) }

            val failure = runCatching { db.transaction { Facilities.insert(field(tenantId)) } }.exceptionOrNull()
            assertTrue(failure != null && failure.isDuplicate(), "$failure")
            db.transaction { Facilities.insert(field(UUID.randomUUID())) }

            assertEquals(2L, db.transaction { Facilities.selectAll().count() })
        }
    }

    @Test
    fun `Members without a phone number do not clash but the same phone does`() = runBlocking {
        withDatabase { db ->
            fun member(phone: String?) = TenantMember(UUID.randomUUID(), tenantId, displayName = "M", phone = phone)

            db.transaction { TenantMembers.insert(member(null)) }
            db.transaction { TenantMembers.insert(member(null)) }
            db.transaction { TenantMembers.insert(member("+6591234567")) }

            val failure = runCatching { db.transaction { TenantMembers.insert(member("+6591234567")) } }.exceptionOrNull()
            assertTrue(failure != null && failure.isDuplicate(), "$failure")
        }
    }

    @Test
    fun `A booking keeps everything it was made with`() = runBlocking {
        withDatabase { db ->
            val start = Instant.parse("2026-10-05T01:00:00Z")
            val booking =
                Booking(
                    id = UUID.randomUUID(),
                    tenantId = tenantId,
                    facilityId = UUID.randomUUID(),
                    startUtc = start,
                    endUtc = start.plusSeconds(2 * 3600),
                    conduct = "Section training",
                    description = "Bring water",
                    pocName = "3SG Tan",
                    pocPhone = "+6598765432",
                    bookedByMemberId = UUID.randomUUID(),
                    unitId = UUID.randomUUID(),
                    batchId = UUID.randomUUID(),
                )

            val stored = db.transaction {
                Bookings.insert(booking)
                Bookings.selectAll().where { Bookings.id eq booking.id }.single().toBooking()
            }

            assertEquals(start, stored.startUtc)
            assertEquals(start.plusSeconds(2 * 3600), stored.endUtc)
            assertEquals("3SG Tan", stored.pocName)
            assertEquals("+6598765432", stored.pocPhone)
            assertEquals(booking.bookedByMemberId, stored.bookedByMemberId)
            assertNull(stored.updatedByMemberId)
            assertNull(stored.cancelledAt)
            assertEquals(1, stored.revision)
        }
    }
}
