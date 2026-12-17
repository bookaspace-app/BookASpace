package app.bookaspace.data

import app.bookaspace.accounts.Accounts
import app.bookaspace.audit.AuditEntries
import app.bookaspace.bookings.BookingCalendarEvents
import app.bookaspace.bookings.Bookings
import app.bookaspace.config.ConnectionString
import app.bookaspace.facilities.Facilities
import app.bookaspace.facilities.FacilityTeams
import app.bookaspace.legacy.LoginCodes
import app.bookaspace.legacy.RosterEntries
import app.bookaspace.members.Invites
import app.bookaspace.members.MemberClaimTokens
import app.bookaspace.members.Members
import app.bookaspace.outbox.OutboxMessages
import app.bookaspace.telegram.TelegramLinkTokens
import app.bookaspace.telegram.TelegramLinks
import app.bookaspace.tenants.CalendarConnections
import app.bookaspace.tenants.Teams
import app.bookaspace.tenants.Tenants
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils

/**
 * The schema: the table objects are what the code uses, and the SQL files in `db/migration` (Flyway, `V1__initial_schema.sql`, `V2__...`) are what is run on a
 * database. The two are kept the same by a test, so a table object is never changed without a migration that does the same, and the other way round.
 *
 * Writing a migration: change the table objects, run `migrator diff` against a database that has the migrations so far, and copy what it prints into the next
 * `V<n>__<what>.sql`.
 */
object Schema {
    /** Every table the code uses, in the order they can be made in. */
    val tables: List<Table> =
        listOf(
            Accounts, Tenants, Teams, CalendarConnections, Members, Invites, MemberClaimTokens, Facilities, FacilityTeams, Bookings, BookingCalendarEvents, TelegramLinks,
            TelegramLinkTokens, OutboxMessages, AuditEntries, LoginCodes, RosterEntries,
        )

    private fun flyway(connectionString: ConnectionString): Flyway =
        Flyway.configure()
            .dataSource(connectionString.jdbcUrl, connectionString.user, connectionString.password)
            .locations("classpath:db/migration")
            .validateMigrationNaming(true)
            .load()

    /** Runs the migrations that have not been run. Returns how many it ran. The database has to exist. */
    fun migrate(connectionString: ConnectionString): Int = flyway(connectionString).migrate().migrationsExecuted

    /** What is wrong with the database for this version of the code: migrations not run, or a schema that is not what the table objects describe. Empty if nothing. */
    suspend fun problems(connectionString: ConnectionString, db: Database): List<String> {
        val problems = mutableListOf<String>()
        val info = flyway(connectionString).info()
        val pending = info.pending().map { it.version?.toString() ?: it.description }
        if (pending.isNotEmpty()) {
            problems += "Migrations not run: " + pending.joinToString(", ")
        }
        if (info.all().any { it.state.isFailed }) {
            problems += "A migration failed"
        }
        if (problems.isEmpty()) {
            problems += differences(db).map { "Schema differs: $it" }
        }
        return problems
    }

    /** What would have to be run to make [db] match the table objects, as Exposed works it out from the database's own metadata. Nothing is changed. */
    suspend fun differences(db: Database): List<String> =
        db.transaction {
            // Exposed remembers which tables exist, and does not know about what was run on the side
            db.exposed.dialectMetadata.resetCaches()
            MigrationUtils.statementsRequiredForDatabaseMigration(*tables.toTypedArray(), withLogs = false)
        }

    /** The statement to make a database, for the migrator and the tests. */
    fun createDatabaseSql(name: String): String = "CREATE DATABASE IF NOT EXISTS ${quote(name)}"

    fun dropDatabaseSql(name: String): String = "DROP DATABASE IF EXISTS ${quote(name)}"

    private fun quote(identifier: String): String = "`" + identifier.replace("`", "``") + "`"
}
