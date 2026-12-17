package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.config.ConnectionString
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Schema
import app.bookaspace.fbs.telemetry.FbsMetrics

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

        Database(connectionString.withDatabase(null), FbsMetrics.noop(), poolName = "fbs-migrator-server").use { server ->
            server.transaction { exec(Schema.createDatabaseSql(database)) }
        }
    }
}
