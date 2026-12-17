package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.config.ConnectionString
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.migrator.commands.ApplyCommand
import app.bookaspace.fbs.migrator.commands.DatabaseTarget
import app.bookaspace.fbs.migrator.commands.DiffCommand
import app.bookaspace.fbs.migrator.commands.ListTenantsCommand
import app.bookaspace.fbs.migrator.commands.PromoteAdminCommand
import app.bookaspace.fbs.migrator.commands.PurgeTenantsCommand
import app.bookaspace.fbs.migrator.commands.SuspendCommand
import app.bookaspace.fbs.telemetry.FbsMetrics
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import kotlinx.coroutines.runBlocking

/** What the commands work with, made when one is run: the connection string, and the database on it. */
class Services(connectionString: ConnectionString) : AutoCloseable {
    val target = DatabaseTarget(connectionString)
    private val connection = connectionString

    /** Made when it is first used, so a command that creates the database first connects to it afterwards. */
    private val opened = lazy { Database(connection, FbsMetrics.noop(), poolName = "fbs-migrator") }
    val db: Database by opened

    override fun close() {
        if (opened.isInitialized()) opened.value.close()
    }
}

/**
 * A command that works on the database in `ConnectionStrings__db` (configuration comes from the environment alone). What [execute] returns is the exit code
 * (`diff` gives 2 when there is something to change), and one that throws is 1, with its message on standard error.
 */
abstract class DatabaseCommand(name: String, private val description: String) : CliktCommand(name) {
    override fun help(context: Context): String = description

    abstract suspend fun execute(services: Services): Int

    override fun run() {
        val code =
            try {
                runBlocking {
                    val config = Configuration.load(System.getenv())
                    val connectionString = config["ConnectionStrings:db"]?.takeIf { it.isNotEmpty() } ?: throw IllegalStateException("ConnectionStrings:db is required.")
                    Services(ConnectionString.parse(connectionString)).use { execute(it) }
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
    val allowDestructive by option("--allow-destructive", help = "Allow dropping columns.").flag()
    val createDatabase by option("--create-database", help = "Create the database first if it isn't there, for a fresh server.").flag()

    override suspend fun execute(services: Services): Int {
        ApplyCommand(services.db, services.target).apply(allowDestructive, createDatabase)
        return 0
    }
}

private class PromoteAdmin : DatabaseCommand("promote-admin", PromoteAdminCommand.DESCRIPTION) {
    val tenant by option("--tenant", help = "The slug of the organisation.").required()
    val phone by option("--phone", help = "The member's phone number: +6591234567, 6591234567 (as in the old sheet) or 9123 4567 (local).").required()

    override suspend fun execute(services: Services) = PromoteAdminCommand(services.db).promote(tenant, phone)
}

private class Suspend : DatabaseCommand("suspend", SuspendCommand.SUSPEND_DESCRIPTION) {
    val tenant by option("--tenant", help = "The slug of the organisation.").required()

    override suspend fun execute(services: Services) = SuspendCommand(services.db).suspend(tenant)
}

private class Unsuspend : DatabaseCommand("unsuspend", SuspendCommand.UNSUSPEND_DESCRIPTION) {
    val tenant by option("--tenant", help = "The slug of the organisation.").required()

    override suspend fun execute(services: Services) = SuspendCommand(services.db).unsuspend(tenant)
}

private class ListTenants : DatabaseCommand("list-tenants", ListTenantsCommand.DESCRIPTION) {
    override suspend fun execute(services: Services) = ListTenantsCommand(services.db).list()
}

private class PurgeTenants : DatabaseCommand("purge-tenants", PurgeTenantsCommand.DESCRIPTION) {
    val tenant by option("--tenant", help = "Only this one, by its slug.")
    val early by option("--early", help = "Delete it before the time is up. Only for one that an admin has asked to be deleted, and for when somebody has to be erased sooner.").flag()
    val dryRun by option("--dry-run", help = "Say what would be deleted, and delete nothing.").flag()

    override suspend fun execute(services: Services) = PurgeTenantsCommand(services.db).purge(tenant, early, dryRun)
}

/** The command line: `<command> [--option value | --option=value | --flag]`, `--help` for the commands, or the options of one. */
object Cli {
    fun run(args: List<String>) {
        Migrator().subcommands(Diff(), Apply(), PromoteAdmin(), Suspend(), Unsuspend(), ListTenants(), PurgeTenants()).main(args)
    }
}
