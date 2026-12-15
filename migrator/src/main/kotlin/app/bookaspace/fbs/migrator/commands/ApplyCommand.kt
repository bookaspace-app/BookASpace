package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.SchemaInspector
import app.bookaspace.fbs.data.entities.Tables
import org.slf4j.LoggerFactory

class ApplyCommand(private val db: Database, private val target: DatabaseTarget) {
    private val logger = LoggerFactory.getLogger(ApplyCommand::class.java)

    /**
     * Makes the tables match the entities. Stops before dropping columns unless told it may.
     *
     * @param allowDestructive Allow dropping columns. (The C# also dropped leftover schema diff tables; the inspection here makes none.)
     * @param createDatabase Create the database first if it isn't there, for a fresh server.
     */
    suspend fun apply(allowDestructive: Boolean = false, createDatabase: Boolean = false) {
        logger.info("Applying pending database schema changes. AllowDestructive: {}; CreateDatabase: {}", allowDestructive, createDatabase)

        if (createDatabase) {
            target.createIfMissing()
            logger.info("Database {} is there.", target.name)
        }

        val report = SchemaInspector.inspect(db)
        logger.info("Collected schema differences for {} entities.", Tables.all.size)
        SchemaDifferenceLogger.write(logger, report)

        if (!report.hasDifferences) {
            return
        }

        if (report.hasDestructiveChanges && !allowDestructive) {
            logger.warn("Destructive database changes were detected and --allow-destructive was not supplied.")
            throw IllegalStateException("Destructive database changes detected. Review the diff and rerun with --allow-destructive after approval.")
        }

        SchemaInspector.apply(db, report, allowDestructive)
        logger.info("Database schema changes were applied.")

        // Applying should leave nothing to change. If it doesn't, say so now rather than at startup
        val after = SchemaInspector.inspect(db)
        if (after.hasDifferences) {
            SchemaDifferenceLogger.write(logger, after, asErrors = true)
            throw IllegalStateException("The schema still differs from the entities after it was applied.")
        }
    }

    companion object {
        const val DESCRIPTION = "Makes the tables match the entities. Stops before dropping columns unless told it may."
    }
}
