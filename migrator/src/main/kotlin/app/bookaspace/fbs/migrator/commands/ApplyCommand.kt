package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.config.ConnectionString
import app.bookaspace.fbs.data.Schema
import org.slf4j.LoggerFactory

class ApplyCommand(private val connectionString: ConnectionString, private val target: DatabaseTarget) {
    private val logger = LoggerFactory.getLogger(ApplyCommand::class.java)

    /**
     * Runs the migrations that have not been run (Flyway, from `db/migration`).
     *
     * @param createDatabase Create the database first if it isn't there, for a fresh server.
     */
    suspend fun apply(createDatabase: Boolean = false) {
        if (createDatabase) {
            target.createIfMissing()
            logger.info("Database {} is there.", target.name)
        }

        val ran = Schema.migrate(connectionString)
        logger.info("Ran {} migrations.", ran)
    }

    companion object {
        const val DESCRIPTION = "Runs the migrations that have not been run."
    }
}
