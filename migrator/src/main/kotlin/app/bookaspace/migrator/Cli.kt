package app.bookaspace.migrator

import app.bookaspace.config.DatabaseSettings
import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.migrator.commands.ApplyCommand
import app.bookaspace.migrator.commands.DiffCommand
import app.bookaspace.migrator.commands.ListTenantsCommand
import app.bookaspace.migrator.commands.PromoteAdminCommand
import app.bookaspace.migrator.commands.PurgeTenantsCommand
import app.bookaspace.migrator.commands.SuspendCommand
import app.bookaspace.telemetry.BookASpaceMetrics
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import kotlinx.coroutines.runBlocking

/** What the commands work with, made when one is run: the database settings, and the database on them. */
class Services(val connection: DatabaseSettings) : AutoCloseable {
    /** Made when it is first used, so a command that creates the database first connects to it afterwards. */
    private val opened = lazy { Database(connection, BookASpaceMetrics.noop(), poolName = "bookaspace-migrator") }
    val db: Database by opened
    val repos: Repositories by lazy { Repositories(db) }

    override fun close() {
        if (opened.isInitialized()) opened.value.close()
    }
}

/**
 * A command that works on the database in `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD`, the variables the API reads (or the options with the same
 * names). What [execute] returns is the exit code (`diff` gives 2 when the database differs from the table objects), and one that throws is 1, with its message
 * on standard error.
 */
abstract class DatabaseCommand(name: String, private val description: String) : CliktCommand(name) {
    private val url by option("--database-url", envvar = "DATABASE_URL", help = "The JDBC URL of the database, such as jdbc:mysql://127.0.0.1:4000/bookaspace.").required()
    private val user by option("--database-user", envvar = "DATABASE_USER", help = "Its user. Prefer the variable: arguments can be seen by other users of the machine.")
    private val password by option("--database-password", envvar = "DATABASE_PASSWORD", help = "Its password. Prefer the variable.")

    override fun help(context: Context): String = description

    abstract suspend fun execute(services: Services): Int

    override fun run() {
        val code =
            try {
                runBlocking {
                    Services(DatabaseSettings(url, user, password)).use { execute(it) }
                }
            } catch (e: Exception) {
                echo(e.message ?: e.toString(), err = true)
                1
            }
        if (code != 0) throw ProgramResult(code)
    }
}

private class Migrator : CliktCommand("migrator") {
    override fun help(context: Context): String = "The database migrator: diff and apply the schema, and the commands the operators run."

    override val printHelpOnEmptyArgs get() = true

    override fun run() = Unit
}

private class Diff : DatabaseCommand("diff", DiffCommand.DESCRIPTION) {
    override suspend fun execute(services: Services) = DiffCommand(services.db).diff()
}

private class Apply : DatabaseCommand("apply", ApplyCommand.DESCRIPTION) {
    val createDatabase by option("--create-database", help = "Create the database first if it isn't there, for a fresh server.").flag()

    override suspend fun execute(services: Services): Int {
        ApplyCommand(services.connection).apply(createDatabase)
        return 0
    }
}

private class PromoteAdmin : DatabaseCommand("promote-admin", PromoteAdminCommand.DESCRIPTION) {
    val tenant by option("--tenant", help = "The slug of the organisation.").required()
    val phone by option("--phone", help = "The member's phone number: +6591234567, 6591234567 (as in the old sheet) or 9123 4567 (local).").required()

    override suspend fun execute(services: Services) = PromoteAdminCommand(services.repos).promote(tenant, phone)
}

private class Suspend : DatabaseCommand("suspend", SuspendCommand.SUSPEND_DESCRIPTION) {
    val tenant by option("--tenant", help = "The slug of the organisation.").required()

    override suspend fun execute(services: Services) = SuspendCommand(services.repos).suspend(tenant)
}

private class Unsuspend : DatabaseCommand("unsuspend", SuspendCommand.UNSUSPEND_DESCRIPTION) {
    val tenant by option("--tenant", help = "The slug of the organisation.").required()

    override suspend fun execute(services: Services) = SuspendCommand(services.repos).unsuspend(tenant)
}

private class ListTenants : DatabaseCommand("list-tenants", ListTenantsCommand.DESCRIPTION) {
    override suspend fun execute(services: Services) = ListTenantsCommand(services.repos).list()
}

private class PurgeTenants : DatabaseCommand("purge-tenants", PurgeTenantsCommand.DESCRIPTION) {
    val tenant by option("--tenant", help = "Only this one, by its slug.")
    val early by option("--early", help = "Delete it before the time is up. Only for one that an admin has asked to be deleted, and for when somebody has to be erased sooner.").flag()
    val dryRun by option("--dry-run", help = "Say what would be deleted, and delete nothing.").flag()

    override suspend fun execute(services: Services) = PurgeTenantsCommand(services.repos).purge(tenant, early, dryRun)
}

/** The command line: `<command> [--option value | --option=value | --flag]`, `--help` for the commands, or the options of one. */
object Cli {
    fun run(args: List<String>) {
        Migrator().subcommands(Diff(), Apply(), PromoteAdmin(), Suspend(), Unsuspend(), ListTenants(), PurgeTenants()).main(args)
    }
}
