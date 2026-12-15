package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Tables
import app.bookaspace.fbs.testing.TestDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SchemaValidatorTests {
    private suspend fun withDatabase(applySchema: Boolean = true, block: suspend (Database) -> Unit) {
        TestDatabase.create(withSchema = applySchema).use { block(it.connect()) }
    }

    @Test
    fun `An empty database is missing every table`() = runBlocking {
        withDatabase(applySchema = false) { db ->
            val problems = SchemaValidator.findProblems(db)

            assertEquals(Tables.all.size, problems.size)
            assertTrue("Table Booking is missing" in problems)
        }
    }

    @Test
    fun `A database with the schema applied has no problems`() = runBlocking {
        withDatabase { db -> assertEquals(emptyList(), SchemaValidator.findProblems(db)) }
    }

    @Test
    fun `A missing column is a problem`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE RosterEntry DROP COLUMN Unit")

            assertEquals(listOf("Column RosterEntry.Unit is missing"), SchemaValidator.findProblems(db))
        }
    }

    @Test
    fun `A missing index is a problem`() = runBlocking {
        withDatabase { db ->
            db.execute("DROP INDEX UX_Facility_TenantId_Name ON Facility")

            assertEquals(listOf("Index Facility.UX_Facility_TenantId_Name is missing"), SchemaValidator.findProblems(db))
        }
    }

    @Test
    fun `Extra columns and indexes are fine so the previous version keeps working`() = runBlocking {
        withDatabase { db ->
            db.execute("ALTER TABLE Facility ADD COLUMN Retired INT NULL")
            db.execute("CREATE INDEX IX_Facility_Retired ON Facility (Retired)")

            assertEquals(emptyList(), SchemaValidator.findProblems(db))
        }
    }

    @Test
    fun `Checking changes nothing`() = runBlocking {
        withDatabase(applySchema = false) { db ->
            SchemaValidator.findProblems(db)

            // No tables created, and none of the temporary ones a schema diff would leave
            assertEquals(emptyList(), SchemaInspector.read(db).tables.toList())
        }
    }
}
