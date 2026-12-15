package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tables
import app.bookaspace.fbs.testing.TestDatabase
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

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
                val created = db.queryOne("SHOW CREATE TABLE ${table.sql}") { it.string(2) }!!
                assertEquals(whitespace(reference.getValue(table.tableName)), whitespace(created), "the table ${table.tableName}")
            }
        }
    }

    private fun whitespace(text: String) = text.trim().replace(Regex("\\s+"), " ")

    @Test
    fun `Creating the schema twice is an error and not a silent change`() = runBlocking {
        withDatabase { db ->
            val failure = runCatching { Schema.createAll(db) }.exceptionOrNull()
            assertTrue(failure != null && failure.message!!.contains("already exists"))
        }
    }

    @Test
    fun `A database without the tables is reported as needing all of them`() = runBlocking {
        withDatabase(applySchema = false) { db ->
            val report = SchemaInspector.inspect(db)

            assertTrue(report.hasDifferences)
            assertEquals(Tables.all.size, report.tables.size)
            assertTrue(report.tables.all { it.missing })
            assertFalse(report.hasDestructiveChanges)
            assertEquals(Tables.all.size, SchemaInspector.plan(report).size)
        }
    }

    @Test
    fun `Applying the schema leaves nothing to change and no temporary tables`() = runBlocking {
        withDatabase { db ->
            val report = SchemaInspector.inspect(db)

            assertFalse(report.hasDifferences, report.toString())
            assertEquals(emptyList(), SchemaInspector.plan(report))
            // The inspector reads, and makes nothing to compare with
            assertEquals(Tables.all.map { it.tableName }.sorted(), SchemaInspector.read(db).tables.map { it.name }.sorted())
        }
    }

    @Test
    fun `Applying a difference report to an empty database makes the schema`() = runBlocking {
        withDatabase(applySchema = false) { db ->
            SchemaInspector.apply(db, SchemaInspector.inspect(db))

            assertFalse(SchemaInspector.inspect(db).hasDifferences)
            assertEquals(emptyList(), SchemaValidator.findProblems(db))
        }
    }

    @Test
    fun `A column that is missing is added without being destructive`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE RosterEntry DROP COLUMN Unit")

            val report = SchemaInspector.inspect(db)

            val table = report.tables.single()
            assertEquals("RosterEntry", table.tableName)
            assertTrue(table.addColumns.single().message.contains("Unit"))
            assertFalse(report.hasDestructiveChanges)

            SchemaInspector.apply(db, report)
            assertFalse(SchemaInspector.inspect(db).hasDifferences)
        }
    }

    @Test
    fun `A column that has changed type or nullability is an update`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE Facility MODIFY COLUMN Name varchar(50) NOT NULL")
            db.execute("ALTER TABLE Facility MODIFY COLUMN `Group` varchar(100) NOT NULL")

            val report = SchemaInspector.inspect(db)

            assertEquals(listOf("Name", "Group"), report.tables.single().updateColumns.map { it.columnName })
            assertFalse(report.hasDestructiveChanges)
            SchemaInspector.apply(db, report)
            assertFalse(SchemaInspector.inspect(db).hasDifferences)
        }
    }

    @Test
    fun `A column that is no longer in the entity is a destructive change that is only applied when it is allowed`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE Facility ADD COLUMN Retired INT NULL")

            val report = SchemaInspector.inspect(db)

            assertTrue(report.hasDestructiveChanges)
            assertTrue(report.tables.single().deleteColumns.single().message.contains("Retired"))

            SchemaInspector.apply(db, report, allowDestructive = false)
            assertTrue(SchemaInspector.inspect(db).hasDestructiveChanges)
            SchemaInspector.apply(db, report, allowDestructive = true)
            assertFalse(SchemaInspector.inspect(db).hasDifferences)
        }
    }

    @Test
    fun `A dropped index is a difference and putting it back is not destructive`() = runBlocking {
        withDatabase { db ->
            db.execute("DROP INDEX UX_Facility_TenantId_Name ON Facility")

            val report = SchemaInspector.inspect(db)

            assertTrue(report.hasDifferences)
            assertFalse(report.hasDestructiveChanges)
            assertEquals(MissingIndex("Facility", "UX_Facility_TenantId_Name", isUnique = true), report.missingIndexes.single())

            SchemaInspector.apply(db, report)

            assertFalse(SchemaInspector.inspect(db).hasDifferences)
        }
    }

    @Test
    fun `The indexes are read with their columns in order`() = runBlocking {
        withDatabase { db ->
            val index = SchemaInspector.read(db)["Booking"]!!.indexes.single { it.name == "IX_Booking_TenantId_FacilityId_Start_End" }

            assertEquals(listOf("TenantId", "FacilityId", "StartUtc", "EndUtc"), index.columns)
            assertFalse(index.unique)
            assertTrue(SchemaInspector.read(db)["Facility"]!!.indexes.single().unique)
        }
    }

    @Test
    fun `Two facilities in a tenant cannot share a name but two tenants can`() = runBlocking {
        withDatabase { db ->
            fun field(tenant: UUID) = Facility(UUID.randomUUID(), tenant, "Field")
            db.insert(Facilities, field(tenantId))

            val failure = runCatching { db.insert(Facilities, field(tenantId)) }.exceptionOrNull()
            assertTrue(failure != null && failure.isDuplicate(), "$failure")
            db.insert(Facilities, field(UUID.randomUUID()))

            assertEquals(2, db.count("SELECT COUNT(*) FROM Facility"))
        }
    }

    @Test
    fun `Members without a phone number do not clash but the same phone does`() = runBlocking {
        withDatabase { db ->
            fun member(phone: String?) = TenantMember(UUID.randomUUID(), tenantId, displayName = "M", phone = phone)

            db.insert(TenantMembers, member(null))
            db.insert(TenantMembers, member(null))
            db.insert(TenantMembers, member("+6591234567"))

            val failure = runCatching { db.insert(TenantMembers, member("+6591234567")) }.exceptionOrNull()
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

            db.insert(Bookings, booking)
            val stored = db.selectOne(Bookings, "WHERE Id = ?", booking.id)!!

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
