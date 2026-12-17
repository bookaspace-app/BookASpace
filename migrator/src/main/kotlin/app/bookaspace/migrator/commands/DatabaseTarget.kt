package app.bookaspace.migrator.commands

import app.bookaspace.config.ConnectionString
import app.bookaspace.data.Database
import app.bookaspace.data.Schema
import app.bookaspace.telemetry.BookASpaceMetrics

/**
 * The database the migrator works on, from `ConnectionStrings__db`.
 */
class DatabaseTarget(private val connectionString: ConnectionString) {
    val name: String? get() = connectionString.database

    /** Creates the database if it isn't there, for when it is run against a fresh server. */
    suspend fun createIfMissing() {
        val database = connectionString.database
        if (database.isNullOrBlank()) {
            throw IllegalStateException("The connection string has to name the database to create.")
        }

        Database(connectionString.withDatabase(null), BookASpaceMetrics.noop(), poolName = "bookaspace-migrator-server").use { server ->
            server.transaction { exec(Schema.createDatabaseSql(database)) }
        }
    }
}
