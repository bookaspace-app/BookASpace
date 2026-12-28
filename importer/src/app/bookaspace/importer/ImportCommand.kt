package app.bookaspace.importer

import app.bookaspace.config.DatabaseSettings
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
import java.sql.SQLException
import kotlinx.coroutines.runBlocking

/**
 * The command line. The old database is `IMPORT_SOURCE_URL`, `IMPORT_SOURCE_USER` and `IMPORT_SOURCE_PASSWORD`, and the new one is the API's `DATABASE_URL`,
 * `DATABASE_USER` and `DATABASE_PASSWORD`; each can also be an option. The passwords are never printed.
 */
class ImportCommand(private val env: Map<String, String>, private val out: (String) -> Unit, private val err: (String) -> Unit) : CliktCommand("bookaspace-import") {
    var exitCode = 0
        private set

    init {
        configureContext { envvarReader = { env[it] } }
    }

    private val sourceUrl by option("--source-url", envvar = "IMPORT_SOURCE_URL", help = "The JDBC URL of the old database, which names it. Only ever read.")
    private val sourceUser by option("--source-user", envvar = "IMPORT_SOURCE_USER", help = "Its user: one that can only read it.")
    private val sourcePassword by option("--source-password", envvar = "IMPORT_SOURCE_PASSWORD", help = "Its password. Prefer the variable: arguments can be seen by other users of the machine.")
    private val databaseUrl by option("--database-url", envvar = "DATABASE_URL", help = "The JDBC URL of the new database, which names it.")
    private val databaseUser by option("--database-user", envvar = "DATABASE_USER", help = "Its user.")
    private val databasePassword by option("--database-password", envvar = "DATABASE_PASSWORD", help = "Its password. Prefer the variable.")
    private val dryRun by option("--dry-run", help = "Read, map and compare, and write nothing. Prints the same report.").flag()

    override fun help(context: Context): String =
        "Copies the database of the old version into the new database, which `DATABASE_URL` names and which has to have been migrated. " +
            "Safe to run again: unchanged rows are skipped, changed rows are updated, new rows are added. Exit code: 0 all imported, 2 some rows failed, 1 stopped, 64 bad arguments."

    override fun run() {
        exitCode = runBlocking { execute() }
    }

    private suspend fun execute(): Int {
        val old = settings(sourceUrl, sourceUser, sourcePassword, "IMPORT_SOURCE_URL") ?: return USAGE
        val new = settings(databaseUrl, databaseUser, databasePassword, "DATABASE_URL") ?: return USAGE
        if (old.url.substringBefore('?') == new.url.substringBefore('?')) {
            err("The old and the new database are the same one. The importer would copy a database onto itself.")
            return USAGE
        }

        return try {
            Database(new, BookASpaceMetrics.noop(), poolName = "bookaspace-importer").use { db ->
                val problems = Schema.problems(new, db)
                if (problems.isNotEmpty()) {
                    err("The new database does not have the schema this version needs: ${problems.joinToString("; ")}. Run `migrator apply` on it first.")
                    return@use STOPPED
                }

                OldDatabase(old).use { source ->
                    out(if (dryRun) "Dry run: nothing will be written." else "Importing.")
                    val report = Importer(source, Repositories(db), dryRun, out).run()
                    out(report.render(if (dryRun) "Dry run (nothing was written):" else "Import:"))
                    if (report.failed == 0) 0 else FAILED_ROWS
                }
            }
        } catch (e: Exception) {
            err("Stopped: ${e.message?.lineSequence()?.first() ?: e::class.simpleName}" + ((e.cause as? SQLException)?.let { " (SQL state ${it.sqlState}, code ${it.errorCode})" } ?: ""))
            STOPPED
        }
    }

    private fun settings(url: String?, user: String?, password: String?, name: String): DatabaseSettings? {
        val parsed = if (url.isNullOrBlank()) null else runCatching { DatabaseSettings(url, user, password) }.getOrNull()
        if (parsed?.name == null) err("$name has to be a JDBC URL that names a database, such as jdbc:mysql://host:4000/name.")
        return parsed?.takeIf { it.name != null }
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
