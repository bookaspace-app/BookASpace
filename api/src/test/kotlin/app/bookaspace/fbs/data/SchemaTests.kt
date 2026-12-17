package app.bookaspace.fbs.data

import app.bookaspace.fbs.testing.TestDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The migrations in `db/migration` and the table objects the code uses describe the same schema. */
class SchemaTests {
    @Test
    fun `A database made by the migrations is what the table objects describe`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            database.connect().use { db -> assertEquals(emptyList(), Schema.differences(db)) }
        }
    }

    @Test
    fun `Running the migrations again changes nothing`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            assertEquals(0, Schema.migrate(database.connectionString))
        }
    }

    @Test
    fun `A database with the migrations run has nothing to complain about at startup`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            database.connect().use { db -> assertEquals(emptyList(), Schema.problems(database.connectionString, db)) }
        }
    }

    @Test
    fun `An empty database is refused with the migrations that have not been run`() = runBlocking {
        TestDatabase.create().use { database ->
            database.connect().use { db ->
                val problems = Schema.problems(database.connectionString, db)
                assertTrue(problems.single().startsWith("Migrations not run: 1"), problems.toString())
            }
        }
    }

    @Test
    fun `A table that was changed behind the migrations' back is found`() = runBlocking {
        TestDatabase.create(withSchema = true).use { database ->
            database.connect().use { db ->
                db.transaction { exec("ALTER TABLE teams ADD COLUMN colour VARCHAR(10) NULL") }

                val problems = Schema.problems(database.connectionString, db)
                assertEquals(1, problems.size)
                assertTrue(problems.single().startsWith("Schema differs: ALTER TABLE teams DROP COLUMN colour"), problems.toString())
            }
        }
    }
}
