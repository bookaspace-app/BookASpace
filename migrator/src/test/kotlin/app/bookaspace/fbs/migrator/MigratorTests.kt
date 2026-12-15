package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Schema
import app.bookaspace.fbs.data.SchemaValidator
import app.bookaspace.fbs.migrator.commands.ApplyCommand
import app.bookaspace.fbs.migrator.commands.DatabaseTarget
import app.bookaspace.fbs.migrator.commands.DiffCommand
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.testing.TestDatabase
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class MigratorTests {
    private data class Commands(val diff: DiffCommand, val apply: ApplyCommand, val db: Database)

    private fun commands(database: TestDatabase): Commands {
        val db = database.connect()
        return Commands(DiffCommand(db), ApplyCommand(db, DatabaseTarget(database.connectionString)), db)
    }

    @Test
    fun `Diff says there is something to apply until it has been`() = runBlocking {
        TestDatabase.create().use { database ->
            val (diff, apply) = commands(database)

            assertEquals(2, diff.diff())
            apply.apply()
            assertEquals(0, diff.diff())
        }
    }

    @Test
    fun `Applying twice changes nothing the second time`() = runBlocking {
        TestDatabase.create().use { database ->
            val commands = commands(database)

            commands.apply.apply()
            commands.apply.apply()

            assertEquals(emptyList(), SchemaValidator.findProblems(commands.db))
        }
    }

    @Test
    fun `Applying puts back an index that was dropped`() = runBlocking {
        TestDatabase.create().use { database ->
            val (diff, apply, db) = commands(database)
            apply.apply()
            db.execute("DROP INDEX UX_Facility_TenantId_Name ON Facility")

            assertEquals(2, diff.diff())
            apply.apply()

            assertEquals(0, diff.diff())
        }
    }

    @Test
    fun `Applying refuses to drop a column unless allowed`() = runBlocking {
        TestDatabase.create().use { database ->
            val (_, apply, db) = commands(database)
            apply.apply()
            db.execute("ALTER TABLE Facility ADD COLUMN Retired INT NULL")

            assertFailsWith<IllegalStateException> { apply.apply() }
            assertTrue(hasColumn(db, "Facility", "Retired"))

            apply.apply(allowDestructive = true)
            assertFalse(hasColumn(db, "Facility", "Retired"))
        }
    }

    @Test
    fun `Applying can create the database first`() = runBlocking {
        val name = "fbs_test_${UUID.randomUUID().toString().replace("-", "")}"
        val server = TestDatabase.server()
        val connectionString = server.withDatabase(name)
        val db = Database(connectionString, FbsMetrics.noop())
        val apply = ApplyCommand(db, DatabaseTarget(connectionString))
        try {
            apply.apply(createDatabase = true)

            assertEquals(emptyList(), SchemaValidator.findProblems(db))
        } finally {
            db.close()
            Database(server, FbsMetrics.noop()).use { it.execute(Schema.dropDatabaseSql(name)) }
        }
    }

    // What a pipeline sees: the exit code, and where the connection string comes from

    @Test
    fun `The exit codes tell a pipeline what happened`() = runBlocking {
        TestDatabase.create().use { database ->
            val connectionString = database.connectionString.toAdoNetString()

            assertEquals(2, run(connectionString, "diff").exitCode)
            assertEquals(0, run(connectionString, "apply").exitCode)
            assertEquals(0, run(connectionString, "diff").exitCode)
        }
    }

    @Test
    fun `A destructive change fails the run until it is allowed`() = runBlocking {
        TestDatabase.create().use { database ->
            val connectionString = database.connectionString.toAdoNetString()
            run(connectionString, "apply")
            database.connect().execute("ALTER TABLE Facility ADD COLUMN Retired INT NULL")

            val refused = run(connectionString, "apply")
            val allowed = run(connectionString, "apply", "--allow-destructive")

            assertNotEquals(0, refused.exitCode)
            assertContains(refused.output, "--allow-destructive")
            assertEquals(0, allowed.exitCode)
        }
    }

    @Test
    fun `Running without a connection string fails and says why`() = runBlocking {
        val result = run(connectionString = null, "diff")

        assertNotEquals(0, result.exitCode)
        assertContains(result.output, "ConnectionStrings:db is required")
    }

    @Test
    fun `The commands are listed and those that read Google are gone`() = runBlocking {
        TestDatabase.create().use { database ->
            val result = run(database.connectionString.toAdoNetString(), "--help")

            for (command in listOf("diff", "apply", "promote-admin", "suspend", "list-tenants", "purge-tenants")) {
                assertContains(result.output, command)
            }

            assertFalse(result.output.contains("import-legacy"))
        }
    }

    private suspend fun hasColumn(db: Database, table: String, column: String): Boolean =
        db.exists("SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", table, column)

    private class Result(val exitCode: Int, val output: String)

    /** Runs the migrator as its own process, as a pipeline does: the same classes, a new JVM, the environment it is given, and what it prints. */
    private suspend fun run(connectionString: String?, vararg arguments: String): Result =
        withContext(Dispatchers.IO) {
            val java = File(System.getProperty("java.home"), "bin/java").path
            val builder =
                ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "app.bookaspace.fbs.migrator.MainKt", *arguments).redirectErrorStream(true)
            builder.environment().remove("ConnectionStrings__db")
            if (connectionString != null) builder.environment()["ConnectionStrings__db"] = connectionString

            val process = builder.start()
            val output = process.inputStream.bufferedReader().readText()
            Result(process.waitFor(), output)
        }
}
