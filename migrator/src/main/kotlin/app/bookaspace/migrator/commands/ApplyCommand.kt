package app.bookaspace.migrator.commands

import app.bookaspace.config.DatabaseSettings
import app.bookaspace.data.Database
import app.bookaspace.data.Schema
import app.bookaspace.telemetry.BookASpaceMetrics
import org.slf4j.LoggerFactory

class ApplyCommand(private val settings: DatabaseSettings) {
    private val logger = LoggerFactory.getLogger(ApplyCommand::class.java)

    /**
     * Runs the migrations that have not been run (Flyway, from `db/migration`).
     *
     * @param createDatabase Create the database first if it isn't there, for a fresh server.
     */
    suspend fun apply(createDatabase: Boolean = false) {
        if (createDatabase) {
            createIfMissing()
            logger.info("Database {} is there.", settings.name)
        }

        val ran = Schema.migrate(settings)
        logger.info("Ran {} migrations.", ran)
    }

    private suspend fun createIfMissing() {
        val database = settings.name
        if (database.isNullOrBlank()) {
            throw IllegalStateException("DATABASE_URL has to name the database to create.")
        }

        Database(settings.inDatabase(null), BookASpaceMetrics.noop(), poolName = "bookaspace-migrator-server").use { server ->
            server.transaction { exec(Schema.createDatabaseSql(database)) }
        }
    }

    companion object {
        const val DESCRIPTION = "Runs the migrations that have not been run."
    }
}
