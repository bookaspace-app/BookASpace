package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.Schema
import org.slf4j.LoggerFactory

class DiffCommand(private val db: Database) {
    private val logger = LoggerFactory.getLogger(DiffCommand::class.java)

    /** Prints the statements that would make the database match the table objects, one for each line ending in `;`, and changes nothing. Returns 2 if there are any. */
    suspend fun diff(): Int {
        val statements = Schema.differences(db)
        if (statements.isEmpty()) {
            logger.info("The database matches the table objects.")
            return 0
        }

        logger.info("The database differs from the table objects in {} statements.", statements.size)
        for (statement in statements) println("$statement;")
        return 2
    }

    companion object {
        const val DESCRIPTION =
            "Prints what would make the database match the table objects, which is what the next migration has to contain, and changes nothing. Exits with 2 when there is something."
    }
}
