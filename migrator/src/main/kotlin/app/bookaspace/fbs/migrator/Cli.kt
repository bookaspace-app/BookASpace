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
import java.io.PrintStream
import kotlinx.coroutines.runBlocking

/** What a command is given by the command line: the options by name (in lower case, without `--`). */
class Arguments(private val values: Map<String, String?>) {
    fun flag(name: String): Boolean = values[name]?.toBooleanStrict() ?: (name in values)

    fun string(name: String): String? = values[name]

    fun required(name: String): String = values[name] ?: error("Required argument '--$name' was not specified.")
}

/** One option of a command, shown in its help. */
class Option(val name: String, val description: String, val isFlag: Boolean = false, val required: Boolean = false)

/** A command of the migrator, with the name and the options the C# one had (ConsoleAppFramework made them from the method). */
class CommandSpec(
    val name: String,
    val description: String,
    val options: List<Option> = emptyList(),
    val run: suspend (Services, Arguments) -> Int,
)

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
 * The command line, as ConsoleAppFramework gave it: `<command> [--option value | --option=value | --flag]`, names in kebab case, matched without
 * regard to case; `--help` lists the commands, or the options of one. Configuration comes from the environment alone (`ConnectionStrings__db`).
 * What a command returns is the exit code (`diff` gives 2 when there is something to change), and one that throws is 1, with its message on
 * standard error.
 */
object Cli {
    val commands: List<CommandSpec> =
        listOf(
            CommandSpec("diff", DiffCommand.DESCRIPTION) { services, _ -> DiffCommand(services.db).diff() },
            CommandSpec(
                "apply",
                ApplyCommand.DESCRIPTION,
                listOf(
                    Option("allow-destructive", "Allow dropping columns.", isFlag = true),
                    Option("create-database", "Create the database first if it isn't there, for a fresh server.", isFlag = true),
                ),
            ) { services, args ->
                ApplyCommand(services.db, services.target).apply(args.flag("allow-destructive"), args.flag("create-database"))
                0
            },
            CommandSpec(
                "promote-admin",
                PromoteAdminCommand.DESCRIPTION,
                listOf(
                    Option("tenant", "The slug of the organisation.", required = true),
                    Option("phone", "The member's phone number: +6591234567, 6591234567 (as in the old sheet) or 9123 4567 (local).", required = true),
                ),
            ) { services, args -> PromoteAdminCommand(services.db).promote(args.required("tenant"), args.required("phone")) },
            CommandSpec("suspend", SuspendCommand.SUSPEND_DESCRIPTION, listOf(Option("tenant", "The slug of the organisation.", required = true))) { services, args ->
                SuspendCommand(services.db).suspend(args.required("tenant"))
            },
            CommandSpec("unsuspend", SuspendCommand.UNSUSPEND_DESCRIPTION, listOf(Option("tenant", "The slug of the organisation.", required = true))) { services, args ->
                SuspendCommand(services.db).unsuspend(args.required("tenant"))
            },
            CommandSpec("list-tenants", ListTenantsCommand.DESCRIPTION) { services, _ -> ListTenantsCommand(services.db).list() },
            CommandSpec(
                "purge-tenants",
                PurgeTenantsCommand.DESCRIPTION,
                listOf(
                    Option("tenant", "Only this one, by its slug."),
                    Option("early", "Delete it before the time is up. Only for one that an admin has asked to be deleted, and for when somebody has to be erased sooner.", isFlag = true),
                    Option("dry-run", "Say what would be deleted, and delete nothing.", isFlag = true),
                ),
            ) { services, args ->
                PurgeTenantsCommand(services.db).purge(args.string("tenant"), args.flag("early"), args.flag("dry-run"))
            },
        )

    /** Runs the command line [args], with [environment] as the environment variables, and gives the exit code. */
    fun run(args: List<String>, environment: Map<String, String>, out: PrintStream, err: PrintStream): Int {
        if (args.isEmpty() || args.first() in HELP) {
            out.print(usage())
            return 0
        }
        if (args.first() == "--version") {
            out.println("fbs-migrator")
            return 0
        }

        val spec = commands.firstOrNull { it.name.equals(args.first(), ignoreCase = true) }
        if (spec == null) {
            err.println("Command '${args.first()}' not found.")
            out.print(usage())
            return 1
        }
        if (args.drop(1).any { it in HELP }) {
            out.print(usage(spec))
            return 0
        }

        val values =
            try {
                parse(spec, args.drop(1))
            } catch (e: IllegalArgumentException) {
                err.println(e.message)
                return 1
            }

        return try {
            runBlocking {
                val config = Configuration.load(environment)
                val connectionString =
                    config["ConnectionStrings:db"]?.takeIf { it.isNotEmpty() } ?: throw IllegalStateException("ConnectionStrings:db is required.")
                Services(ConnectionString.parse(connectionString)).use { spec.run(it, values) }
            }
        } catch (e: Exception) {
            err.println(e.message ?: e.toString())
            1
        }
    }

    private val HELP = setOf("-h", "--help")

    private fun parse(spec: CommandSpec, args: List<String>): Arguments {
        val values = LinkedHashMap<String, String?>()
        var i = 0
        while (i < args.size) {
            val argument = args[i++]
            require(argument.startsWith("--")) { "Argument '$argument' is not recognized." }
            val name = argument.removePrefix("--").substringBefore('=')
            val option = spec.options.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: throw IllegalArgumentException("Argument '$argument' is not recognized.")
            val inline = if ('=' in argument) argument.substringAfter('=') else null
            values[option.name] =
                when {
                    option.isFlag ->
                        inline?.also { require(it.equals("true", ignoreCase = true) || it.equals("false", ignoreCase = true)) { "Argument '--${option.name}' is not a boolean: '$it'." } }?.lowercase()
                            ?: args.getOrNull(i)?.takeIf { it.equals("true", ignoreCase = true) || it.equals("false", ignoreCase = true) }?.also { i++ }?.lowercase()
                            ?: "true"
                    inline != null -> inline
                    else -> args.getOrNull(i++) ?: throw IllegalArgumentException("Argument '--${option.name}' needs a value.")
                }
        }
        spec.options.firstOrNull { it.required && it.name !in values }?.let { throw IllegalArgumentException("Required argument '--${it.name}' was not specified.") }
        return Arguments(values)
    }

    private fun usage(): String = buildString {
        appendLine("Usage: [command] [-h|--help] [--version]")
        appendLine()
        appendLine("Commands:")
        val width = commands.maxOf { it.name.length } + 2
        for (command in commands) appendLine("  ${command.name.padEnd(width)}${command.description}")
    }

    private fun usage(spec: CommandSpec): String = buildString {
        appendLine("Usage: ${spec.name} [options...] [-h|--help] [--version]")
        appendLine()
        appendLine(spec.description)
        if (spec.options.isNotEmpty()) {
            appendLine()
            appendLine("Options:")
            for (option in spec.options) {
                val shown = if (option.required) "--${option.name} <string>" else "--${option.name}"
                appendLine("  $shown  ${option.description}${if (option.required) " (Required)" else if (option.isFlag) " (Default: False)" else ""}")
            }
        }
    }
}
