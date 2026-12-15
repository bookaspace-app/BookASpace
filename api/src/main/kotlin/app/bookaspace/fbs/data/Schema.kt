package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Tables

/**
 * The statements that make the schema from the table definitions (see [Table]), which are the one place it is declared.
 * What they make is what the C# migrator made, which the tests hold them to by comparing `SHOW CREATE TABLE` with a
 * copy of what it made.
 *
 * Tables are `utf8mb4` with the binary collation, which is what TiDB gives them by default and what the unique indexes
 * and the lookups by name and token rely on (they are case-sensitive). It is written out here so that a server with other
 * defaults makes the same tables.
 */
object Schema {
    private const val TABLE_OPTIONS = "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin"

    /** Creates every table, with its indexes. The database must not have them yet: use [SchemaInspector] to bring one up to date. */
    suspend fun createAll(db: Database, tables: List<Table<*>> = Tables.all) {
        for (table in tables) db.execute(createTableSql(table))
    }

    fun createTableSql(table: Table<*>): String {
        val parts = mutableListOf<String>()
        table.columns.forEach { parts += "${it.sql} ${columnDefinition(it)}" }
        parts += "PRIMARY KEY (${table.primaryKey.sql})"
        table.indexes.forEach { parts += indexDefinition(it) }
        return "CREATE TABLE ${table.sql} (\n  ${parts.joinToString(",\n  ")}\n) $TABLE_OPTIONS"
    }

    /** `varchar(36) NOT NULL`, as it is in `CREATE TABLE` and `ALTER TABLE`. */
    fun columnDefinition(column: Column<*, *>): String = "${column.sqlType} ${if (column.nullable) "NULL" else "NOT NULL"}"

    private fun indexDefinition(index: Index<*>): String =
        "${if (index.unique) "UNIQUE KEY" else "KEY"} ${quote(index.name)} (${columnList(index)})"

    private fun columnList(index: Index<*>): String =
        index.columns.joinToString(", ") { "${it.column.sql}${if (it.descending) " DESC" else ""}" }

    fun createIndexSql(table: Table<*>, index: Index<*>): String =
        "CREATE ${if (index.unique) "UNIQUE " else ""}INDEX ${quote(index.name)} ON ${table.sql} (${columnList(index)})"

    fun addColumnSql(table: Table<*>, column: Column<*, *>): String =
        "ALTER TABLE ${table.sql} ADD COLUMN ${column.sql} ${columnDefinition(column)}"

    fun modifyColumnSql(table: Table<*>, column: Column<*, *>): String =
        "ALTER TABLE ${table.sql} MODIFY COLUMN ${column.sql} ${columnDefinition(column)}"

    /** Drops a column, and the data in it: this is the destructive one. */
    fun dropColumnSql(table: Table<*>, columnName: String): String = "ALTER TABLE ${table.sql} DROP COLUMN ${quote(columnName)}"

    fun dropTableSql(tableName: String): String = "DROP TABLE ${quote(tableName)}"

    /** The statement to make a database, for the migrator and the tests. */
    fun createDatabaseSql(name: String): String = "CREATE DATABASE IF NOT EXISTS ${quote(name)}"

    fun dropDatabaseSql(name: String): String = "DROP DATABASE IF EXISTS ${quote(name)}"
}
