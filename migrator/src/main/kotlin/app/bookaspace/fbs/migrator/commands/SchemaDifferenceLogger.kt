package app.bookaspace.fbs.migrator.commands

import app.bookaspace.fbs.data.SchemaDifferenceReport
import org.slf4j.Logger

/**
 * Says what differs, one line for each table and index, as the C# logger did. (The `remarks` count it had, a SqlSugar thing, and
 * the raw SqlSugar diff are not here: there is nothing of either.)
 *
 * Adapted from GeeksHacking/portal.
 */
object SchemaDifferenceLogger {
    /** Writes [report] to [logger]: at info level, or as errors with [asErrors] (for what still differs after it was applied). */
    fun write(logger: Logger, report: SchemaDifferenceReport, asErrors: Boolean = false) {
        fun log(format: String, vararg arguments: Any?) = if (asErrors) logger.error(format, *arguments) else logger.info(format, *arguments)

        if (!report.hasDifferences) {
            logger.info("No pending database schema changes.")
            return
        }

        log("Pending database schema changes detected across {} table(s) and {} missing index(es).", report.tables.size, report.missingIndexes.size)

        for (index in report.missingIndexes) {
            log("{}: missing {} index {}", index.tableName, if (index.isUnique) "unique" else "non-unique", index.indexName)
        }

        for (table in report.tables) {
            log("{}: +{} ~{} -{}", table.tableName, table.addColumns.size, table.updateColumns.size, table.deleteColumns.size)
            for (message in table.differences.map { it.message }.filter { it.isNotBlank() }) {
                log("  {}", message)
            }
        }
    }
}
