package app.bookaspace.fbs.data

import app.bookaspace.fbs.accounts.Accounts
import app.bookaspace.fbs.audit.AuditEntries
import app.bookaspace.fbs.bookings.BookingCalendarEvents
import app.bookaspace.fbs.bookings.Bookings
import app.bookaspace.fbs.config.ConnectionString
import app.bookaspace.fbs.facilities.Facilities
import app.bookaspace.fbs.facilities.FacilityTeams
import app.bookaspace.fbs.legacy.LoginCodes
import app.bookaspace.fbs.legacy.RosterEntries
import app.bookaspace.fbs.members.Invites
import app.bookaspace.fbs.members.MemberClaimTokens
import app.bookaspace.fbs.members.Members
import app.bookaspace.fbs.outbox.OutboxMessages
import app.bookaspace.fbs.telegram.TelegramLinkTokens
import app.bookaspace.fbs.telegram.TelegramLinks
import app.bookaspace.fbs.tenants.CalendarConnections
import app.bookaspace.fbs.tenants.Teams
import app.bookaspace.fbs.tenants.Tenants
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
