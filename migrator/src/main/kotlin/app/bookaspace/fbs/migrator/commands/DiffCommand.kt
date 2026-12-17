package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Migration
import org.slf4j.LoggerFactory

class DiffCommand(private val db: Database) {
    private val logger = LoggerFactory.getLogger(DiffCommand::class.java)

    /**
     * Shows what applying would change, without changing anything. Exits with 2 when there is
     * something to change, so a pipeline can tell.
     */
    suspend fun diff(): Int {
        logger.info("Inspecting pending database schema differences.")
        val changes = Migration.pending(db)
        if (changes.isEmpty()) {
            logger.info("No pending database schema changes.")
            return 0
        }

        logger.info("Pending database schema changes: {}.", changes.size)
        for (change in changes) logger.info("  {}{}", change.sql, if (change.destructive) "   (destructive)" else "")
        return 2
    }

    companion object {
        const val DESCRIPTION = "Shows what applying would change, without changing anything. Exits with 2 when there is something to change, so a pipeline can tell."
    }
}
