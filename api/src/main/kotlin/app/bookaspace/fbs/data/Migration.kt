package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Tables
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.migration.jdbc.MigrationUtils

/**
 * What a database needs to match the table objects in `data.entities`, as Exposed's [MigrationUtils] works it out from the database's metadata (it reads, and makes
 * no temporary tables to compare with). Used by the migrator (`diff`, `apply`) and, as [problems], by the API at startup.
 *
 * The statements are Exposed's: `CREATE TABLE`, `CREATE INDEX` / `ADD CONSTRAINT ... UNIQUE` for an index that is not there, `ADD` and `MODIFY COLUMN` for a column that
 * is missing or differs in type or nullability, and `DROP COLUMN` for one the tables do not have, which is the one that is destructive.
 */
object Migration {
    /** One statement to run. [destructive] ones take data with them and are only run when that is allowed. */
    class Change(val sql: String) {
        val destructive: Boolean = dropColumn.containsMatchIn(sql)

        override fun toString(): String = sql
    }

    /** What would have to be run to make [db] match [tables], in the order to run it. Nothing is changed. */
    suspend fun pending(db: Database, tables: List<Table> = Tables.all): List<Change> =
        db.transaction {
            // Exposed remembers which tables exist, and does not know about what was run on the side
            db.exposed.dialectMetadata.resetCaches()
            MigrationUtils.statementsRequiredForDatabaseMigration(*tables.toTypedArray(), withLogs = false).map(::Change)
        }

    /** Runs [changes], except the destructive ones unless [allowDestructive]. */
    suspend fun apply(db: Database, changes: List<Change>, allowDestructive: Boolean = false) {
        for (change in changes) {
            if (change.destructive && !allowDestructive) continue
            db.transaction { exec(change.sql) }
        }
    }

    /**
     * What the code needs that the database does not have, as `Table X is missing`, `Column X.Y is missing` and `Index X.Y is missing`: empty if there is nothing.
     * What the database has more of, or has differently typed, is not a problem, so the previous version keeps working against a database that the next one has already
     * been applied to. This is what the API checks at startup, so a version whose schema hasn't been applied fails then and not on the first request that needs it.
     */
    suspend fun problems(db: Database, tables: List<Table> = Tables.all): List<String> {
        val statements = pending(db, tables).map { it.sql }
        val missingTables = statements.mapNotNull { createTable.find(it)?.groupValues?.get(1) }
        val problems = missingTables.map { "Table $it is missing" }.toMutableList()
        for (sql in statements) {
            addColumn.find(sql)?.let { problems += "Column ${it.groupValues[1]}.${it.groupValues[2]} is missing" }
            val index = createIndex.find(sql)?.let { it.groupValues[1] to it.groupValues[2] } ?: addUniqueIndex.find(sql)?.let { it.groupValues[2] to it.groupValues[1] }
            if (index != null && index.second !in missingTables) problems += "Index ${index.second}.${index.first} is missing"
        }
        return problems
    }

    private val dropColumn = Regex("^ALTER TABLE \\S+ DROP COLUMN", RegexOption.IGNORE_CASE)
    private val createTable = Regex("^CREATE TABLE (?:IF NOT EXISTS )?`?(\\w+)`?", RegexOption.IGNORE_CASE)
    private val addColumn = Regex("^ALTER TABLE `?(\\w+)`? ADD (?!CONSTRAINT)`?(\\w+)`?", RegexOption.IGNORE_CASE)
    private val createIndex = Regex("^CREATE (?:UNIQUE )?INDEX `?(\\w+)`? ON `?(\\w+)`?", RegexOption.IGNORE_CASE)
    private val addUniqueIndex = Regex("^ALTER TABLE `?(\\w+)`? ADD CONSTRAINT `?(\\w+)`? UNIQUE", RegexOption.IGNORE_CASE)
}
