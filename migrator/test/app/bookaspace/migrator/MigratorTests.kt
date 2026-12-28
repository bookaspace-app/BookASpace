package app.bookaspace.migrator

import app.bookaspace.config.DatabaseSettings
import app.bookaspace.data.Database
import app.bookaspace.data.Schema
import app.bookaspace.migrator.commands.ApplyCommand
import app.bookaspace.migrator.commands.DiffCommand
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.TestDatabase
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class MigratorTests {
    private fun diffAndApply(database: TestDatabase): Pair<DiffCommand, ApplyCommand> {
        val db = database.connect()
        return DiffCommand(db) to ApplyCommand(database.settings)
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
            assertEquals(0, Schema.migrate(database.settings))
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
        val settings = server.inDatabase(name)
        val apply = ApplyCommand(settings)
        try {
            apply.apply(createDatabase = true)

            Database(settings, BookASpaceMetrics.noop()).use { assertEquals(emptyList(), Schema.differences(it)) }
        } finally {
            Database(server, BookASpaceMetrics.noop()).use { db -> db.transaction { exec(Schema.dropDatabaseSql(name)) } }
        }
    }

    // What a pipeline sees: the exit code, and where the database comes from

    @Test
    fun `The exit codes tell a pipeline what happened`() = runBlocking {
        TestDatabase.create().use { database ->
            val connectionString = database.settings

            assertEquals(2, run(connectionString, "diff").exitCode)
            assertEquals(0, run(connectionString, "apply").exitCode)
            assertEquals(0, run(connectionString, "diff").exitCode)
        }
    }

    @Test
    fun `Diff prints the statements that would be needed`() = runBlocking {
        TestDatabase.create().use { database ->
            val connectionString = database.settings
            run(connectionString, "apply")
            database.connect().transaction { exec("ALTER TABLE teams ADD COLUMN colour VARCHAR(10) NULL") }

            val result = run(connectionString, "diff")

            assertEquals(2, result.exitCode)
            assertContains(result.output, "ALTER TABLE teams DROP COLUMN colour;")
        }
    }

    @Test
    fun `Running without a database fails and says why`() = runBlocking {
        val result = run(database = null, "diff")

        assertNotEquals(0, result.exitCode)
        assertContains(result.output, "--database-url")
    }

    @Test
    fun `The commands are listed and those that read Google are gone`() = runBlocking {
        TestDatabase.create().use { database ->
            val result = run(database.settings, "--help")

            for (command in listOf("diff", "apply", "promote-admin", "suspend", "list-tenants", "purge-tenants")) {
                assertContains(result.output, command)
            }

            assertFalse(result.output.contains("import-legacy"))
        }
    }

    private class Result(val exitCode: Int, val output: String)

    /** Runs the migrator as its own process, as a pipeline does: the same classes, a new JVM, the environment it is given, and what it prints. */
    private suspend fun run(database: DatabaseSettings?, vararg arguments: String): Result =
        withContext(Dispatchers.IO) {
            val java = File(System.getProperty("java.home"), "bin/java").path
            val builder =
                ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "app.bookaspace.migrator.MainKt", *arguments).redirectErrorStream(true)
            for (variable in listOf("DATABASE_URL", "DATABASE_USER", "DATABASE_PASSWORD")) builder.environment().remove(variable)
            if (database != null) {
                builder.environment()["DATABASE_URL"] = database.url
                database.user?.let { builder.environment()["DATABASE_USER"] = it }
                database.password?.let { builder.environment()["DATABASE_PASSWORD"] = it }
            }

            val process = builder.start()
            val output = process.inputStream.bufferedReader().readText()
            Result(process.waitFor(), output)
        }
}
