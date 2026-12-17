package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Schema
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
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class MigratorTests {
    private fun diffAndApply(database: TestDatabase): Pair<DiffCommand, ApplyCommand> {
        val db = database.connect()
        return DiffCommand(db) to ApplyCommand(database.connectionString, DatabaseTarget(database.connectionString))
    }

    @Test
    fun `Diff says there is something to apply until it has been`() = runBlocking {
        TestDatabase.create().use { database ->
            val (diff, apply) = diffAndApply(database)

            assertEquals(2, diff.diff())
            apply.apply()
            assertEquals(0, diff.diff())
        }
    }

    @Test
    fun `Applying twice changes nothing the second time`() = runBlocking {
        TestDatabase.create().use { database ->
            val (diff, apply) = diffAndApply(database)

            apply.apply()
            apply.apply()

            assertEquals(0, diff.diff())
            assertEquals(0, Schema.migrate(database.connectionString))
        }
    }

    @Test
    fun `Diff finds a table that was changed by hand`() = runBlocking {
        TestDatabase.create().use { database ->
            val (diff, apply) = diffAndApply(database)
            apply.apply()
            database.connect().transaction { exec("DROP INDEX ix_bookings_tenant_starts ON bookings") }

            assertEquals(2, diff.diff())
        }
    }

    @Test
    fun `Applying can create the database first`() = runBlocking {
        val name = "bookaspace_test_${UUID.randomUUID().toString().replace("-", "")}"
        val server = TestDatabase.server()
        val connectionString = server.withDatabase(name)
        val apply = ApplyCommand(connectionString, DatabaseTarget(connectionString))
        try {
            apply.apply(createDatabase = true)

            Database(connectionString, FbsMetrics.noop()).use { assertEquals(emptyList(), Schema.differences(it)) }
        } finally {
            Database(server, FbsMetrics.noop()).use { db -> db.transaction { exec(Schema.dropDatabaseSql(name)) } }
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
    fun `Diff prints the statements that would be needed`() = runBlocking {
        TestDatabase.create().use { database ->
            val connectionString = database.connectionString.toAdoNetString()
            run(connectionString, "apply")
            database.connect().transaction { exec("ALTER TABLE teams ADD COLUMN colour VARCHAR(10) NULL") }

            val result = run(connectionString, "diff")

            assertEquals(2, result.exitCode)
            assertContains(result.output, "ALTER TABLE teams DROP COLUMN colour;")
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
