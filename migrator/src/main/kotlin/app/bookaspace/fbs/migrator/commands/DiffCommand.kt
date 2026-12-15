package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.SchemaInspector
import app.bookaspace.fbs.data.entities.Tables
import org.slf4j.LoggerFactory

class DiffCommand(private val db: Database) {
    private val logger = LoggerFactory.getLogger(DiffCommand::class.java)

    /**
     * Shows what applying would change, without changing anything. Exits with 2 when there is
     * something to change, so a pipeline can tell.
     */
    suspend fun diff(): Int {
        logger.info("Inspecting pending database schema differences.")

        val report = SchemaInspector.inspect(db)
        logger.info("Collected schema differences for {} entities.", Tables.all.size)

        SchemaDifferenceLogger.write(logger, report)

        return if (report.hasDifferences) 2 else 0
    }

    companion object {
        const val DESCRIPTION = "Shows what applying would change, without changing anything. Exits with 2 when there is something to change, so a pipeline can tell."
    }
}
