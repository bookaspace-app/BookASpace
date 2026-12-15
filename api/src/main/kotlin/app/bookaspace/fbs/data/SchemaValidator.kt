package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Tables

/**
 * Checks, without changing anything, that the database has what the code needs: every table, every
 * column and every declared index.
 *
 * This is what the API runs at startup, so a version whose schema hasn't been applied yet fails then
 * instead of on the first request that needs it. [SchemaInspector] compares more closely, and also reads only. Extra
 * columns and indexes are fine, so the previous version keeps working against a database that the next one has already
 * been applied to.
 */
object SchemaValidator {
    /** What is missing, as `Table X is missing`, `Column X.Y is missing` and `Index X.Y is missing`. Empty if there is nothing. */
    suspend fun findProblems(db: Database, tables: List<Table<*>> = Tables.all): List<String> = findProblems(SchemaInspector.read(db), tables)

    fun findProblems(actual: ActualSchema, tables: List<Table<*>> = Tables.all): List<String> {
        val problems = mutableListOf<String>()
        for (table in tables) {
            val existing = actual[table.tableName]
            if (existing == null) {
                problems += "Table ${table.tableName} is missing"
                continue
            }

            val columns = existing.columns.map { it.name.lowercase() }.toSet()
            table.columns.filter { it.name.lowercase() !in columns }.forEach { problems += "Column ${table.tableName}.${it.name} is missing" }

            val indexes = existing.indexes.map { it.name.lowercase() }.toSet()
            table.indexes.filter { it.name.lowercase() !in indexes }.forEach { problems += "Index ${table.tableName}.${it.name} is missing" }
        }
        return problems
    }
}
