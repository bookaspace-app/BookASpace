package app.bookaspace.importer

import app.bookaspace.config.Configuration
import app.bookaspace.config.ConnectionString
import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.data.Schema
import app.bookaspace.telemetry.BookASpaceMetrics
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import java.sql.SQLException
import kotlinx.coroutines.runBlocking

/**
 * The command line. The old database is `--source` (or `Import__Source`), the new one is `ConnectionStrings__db`, both in the ADO.NET form the API reads. The
 * connection strings, which have passwords in them, are never printed.
 */
class ImportCommand(private val env: Map<String, String>, private val out: (String) -> Unit, private val err: (String) -> Unit) : CliktCommand("bookaspace-import") {
    var exitCode = 0
        private set

    init {
        configureContext { envvarReader = { env[it] } }
    }

    private val source by option("--source", envvar = "Import__Source", help = "The old (.NET version) database, as a connection string. Only ever read. Prefer the variable: arguments can be seen by other users of the machine.").required()
    private val dryRun by option("--dry-run", help = "Read, map and compare, and write nothing. Prints the same report.").flag()

    override fun help(context: Context): String =
        "Copies the database of the .NET version into the new database, which `ConnectionStrings__db` names and which has to have been migrated. " +
            "Safe to run again: unchanged rows are skipped, changed rows are updated, new rows are added. Exit code: 0 all imported, 2 some rows failed, 1 stopped, 64 bad arguments."

    override fun run() {
        exitCode = runBlocking { execute() }
    }

    private suspend fun execute(): Int {
        val oldString = connectionString(source, "--source") ?: return USAGE
        val newString = connectionString(Configuration.load(env)["ConnectionStrings:db"].orEmpty(), "ConnectionStrings__db") ?: return USAGE
        if (oldString.server.equals(newString.server, ignoreCase = true) && oldString.port == newString.port && oldString.database == newString.database) {
            err("The old and the new database are the same one. The importer would copy a database onto itself.")
            return USAGE
        }

        return try {
            Database(newString, BookASpaceMetrics.noop(), poolName = "bookaspace-importer").use { db ->
                val problems = Schema.problems(newString, db)
                if (problems.isNotEmpty()) {
                    err("The new database does not have the schema this version needs: ${problems.joinToString("; ")}. Run `migrator apply` on it first.")
                    return@use STOPPED
                }

                OldDatabase(oldString).use { old ->
                    out(if (dryRun) "Dry run: nothing will be written." else "Importing.")
                    val report = Importer(old, Repositories(db), dryRun, out).run()
                    out(report.render(if (dryRun) "Dry run (nothing was written):" else "Import:"))
                    if (report.failed == 0) 0 else FAILED_ROWS
                }
            }
        } catch (e: Exception) {
            err("Stopped: ${e.message?.lineSequence()?.first() ?: e::class.simpleName}" + ((e.cause as? SQLException)?.let { " (SQL state ${it.sqlState}, code ${it.errorCode})" } ?: ""))
            STOPPED
        }
    }

    private fun connectionString(text: String, name: String): ConnectionString? {
        val parsed = if (text.isBlank()) null else runCatching { ConnectionString.parse(text) }.getOrNull()
        if (parsed?.database == null) err("$name has to be a connection string that names a database, such as Server=host;Port=4000;User ID=name;Password=...;Database=name.")
        return parsed?.takeIf { it.database != null }
    }

    companion object {
        const val FAILED_ROWS = 2
        const val STOPPED = 1
        const val USAGE = 64

        /** Runs the command: the exit code, with what it prints given to [out] and [err]. */
        fun run(args: List<String>, env: Map<String, String>, out: (String) -> Unit, err: (String) -> Unit): Int {
            val command = ImportCommand(env, out, err)
            return try {
                command.parse(args)
                command.exitCode
            } catch (e: UsageError) {
                err(command.getFormattedHelp(e) ?: e.message.orEmpty())
                USAGE
            } catch (e: com.github.ajalt.clikt.core.CliktError) {
                command.getFormattedHelp(e)?.let(out)
                0
            }
        }
    }
}
