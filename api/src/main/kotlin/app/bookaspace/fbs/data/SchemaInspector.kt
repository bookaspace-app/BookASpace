package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Tables

/** A column the database has. [type] is as the database reports it, such as `varchar(36)`. */
data class ActualColumn(val name: String, val type: String, val nullable: Boolean)

/** An index the database has, with its columns in order. The primary key is not one of them. */
data class ActualIndex(val name: String, val unique: Boolean, val columns: List<String>)

data class ActualTable(val name: String, val columns: List<ActualColumn>, val indexes: List<ActualIndex>)

/** What the database has: its tables, found without regard to case, as names are in it. */
class ActualSchema(tables: List<ActualTable>) {
    private val byName = tables.associateBy { it.name.lowercase() }

    val tables: Collection<ActualTable> get() = byName.values

    operator fun get(tableName: String): ActualTable? = byName[tableName.lowercase()]
}

/** A table that is not as its entity has it. */
data class SchemaDifferenceTable(
    val tableName: String,
    /** The table is not there at all, so all of its columns and indexes are to be made with it, and are not listed in [missingIndexes][SchemaDifferenceReport.missingIndexes]. */
    val missing: Boolean,
    val addColumns: List<ColumnDifference>,
    val updateColumns: List<ColumnDifference>,
    /** Columns the database has that the entity does not. Removing them takes the data in them. */
    val deleteColumns: List<ColumnDifference>,
) {
    val hasDifferences: Boolean get() = missing || addColumns.isNotEmpty() || updateColumns.isNotEmpty() || deleteColumns.isNotEmpty()

    val differences: List<ColumnDifference> get() = addColumns + updateColumns + deleteColumns
}

/**
 * One column that differs. [message] says how, for people to read. [expected] is the column as the entity has it, and is
 * null for one the entity does not have. [actual] is the column as the database has it, and is null if it is not there.
 */
data class ColumnDifference(val columnName: String, val message: String, val expected: Column<*, *>?, val actual: ActualColumn?)

data class MissingIndex(val tableName: String, val indexName: String, val isUnique: Boolean)

/** What differs between the database and the tables the code defines. */
data class SchemaDifferenceReport(
    val tables: List<SchemaDifferenceTable>,
    val missingIndexes: List<MissingIndex>,
) {
    val hasDifferences: Boolean get() = tables.isNotEmpty() || missingIndexes.isNotEmpty()

    /** Whether applying the changes would drop a column, and the data in it. */
    val hasDestructiveChanges: Boolean get() = tables.any { it.deleteColumns.isNotEmpty() }
}

/**
 * Compares what the database has with the tables in [Tables] (or others given), by reading `information_schema`, without
 * creating or changing anything, so it can be run by a database user that may only read and write rows. This replaces
 * `SchemaDifferenceInspector`, which asked SqlSugar to make temporary tables to compare with, and so needed
 * `SchemaDiffTempTableCleaner` to clear up after it: that is not needed here.
 *
 * What it looks at: that every table is there; that its columns are (by name), and have the type and nullability the
 * entity declares; that no column is there that the entity does not have (a destructive difference); and that every index
 * by name is. An index that is there with the same name but other columns is not noticed, nor is an index that the
 * entities do not have, as it was not with SqlSugar's comparison.
 *
 * The migrator builds `diff` and `apply` on this: [inspect] gives the report, and [plan] the statements that make the database
 * as the code has it.
 *
 * ```
 * val report = SchemaInspector.inspect(db)
 * if (report.hasDifferences) SchemaInspector.apply(db, report, allowDestructive = false)
 * ```
 */
object SchemaInspector {
    /** Reads what the database that [db] is connected to has. */
    suspend fun read(db: Database): ActualSchema {
        val columns =
            db.query(
                "SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE FROM information_schema.COLUMNS " +
                    "WHERE TABLE_SCHEMA = DATABASE() ORDER BY TABLE_NAME, ORDINAL_POSITION"
            ) { row ->
                row.string(1) to ActualColumn(row.string(2), row.string(3), row.string(4).equals("YES", ignoreCase = true))
            }
        val indexRows =
            db.query(
                "SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME FROM information_schema.STATISTICS " +
                    "WHERE TABLE_SCHEMA = DATABASE() AND INDEX_NAME <> 'PRIMARY' ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX"
            ) { row -> listOf(row.string(1), row.string(2), row.long(3).toString(), row.string(5)) }

        val indexesByTable =
            indexRows
                .groupBy { it[0] }
                .mapValues { (_, rows) ->
                    rows.groupBy { it[1] }.map { (index, parts) -> ActualIndex(index, unique = parts.first()[2] == "0", columns = parts.map { it[3] }) }
                }

        return ActualSchema(
            columns.groupBy({ it.first }, { it.second }).map { (table, tableColumns) -> ActualTable(table, tableColumns, indexesByTable[table] ?: emptyList()) }
        )
    }

    suspend fun inspect(db: Database, tables: List<Table<*>> = Tables.all): SchemaDifferenceReport = compare(read(db), tables)

    /** The comparison itself, for an [actual] that has already been read. */
    fun compare(actual: ActualSchema, tables: List<Table<*>> = Tables.all): SchemaDifferenceReport {
        val differences = mutableListOf<SchemaDifferenceTable>()
        val missingIndexes = mutableListOf<MissingIndex>()

        for (table in tables) {
            val existing = actual[table.tableName]
            if (existing == null) {
                differences +=
                    SchemaDifferenceTable(
                        table.tableName,
                        missing = true,
                        addColumns = table.columns.map { ColumnDifference(it.name, "Add column ${table.tableName}.${it.name} ${Schema.columnDefinition(it)}", it, null) },
                        updateColumns = emptyList(),
                        deleteColumns = emptyList(),
                    )
                continue
            }

            val have = existing.columns.associateBy { it.name.lowercase() }
            val add = mutableListOf<ColumnDifference>()
            val update = mutableListOf<ColumnDifference>()
            for (column in table.columns) {
                val found = have[column.name.lowercase()]
                when {
                    found == null -> add += ColumnDifference(column.name, "Add column ${table.tableName}.${column.name} ${Schema.columnDefinition(column)}", column, null)
                    !found.type.equals(column.sqlType, ignoreCase = true) || found.nullable != column.nullable ->
                        update +=
                            ColumnDifference(
                                column.name,
                                "Change column ${table.tableName}.${column.name} from ${found.type} ${if (found.nullable) "NULL" else "NOT NULL"} to ${Schema.columnDefinition(column)}",
                                column,
                                found,
                            )
                }
            }

            val declared = table.columns.map { it.name.lowercase() }.toSet()
            val delete =
                existing.columns
                    .filter { it.name.lowercase() !in declared }
                    .map { ColumnDifference(it.name, "Drop column ${table.tableName}.${it.name} (${it.type}), which the entity no longer has", null, it) }

            if (add.isNotEmpty() || update.isNotEmpty() || delete.isNotEmpty()) {
                differences += SchemaDifferenceTable(table.tableName, missing = false, add, update, delete)
            }

            val indexes = existing.indexes.map { it.name.lowercase() }.toSet()
            table.indexes
                .filter { it.name.lowercase() !in indexes }
                .forEach { missingIndexes += MissingIndex(table.tableName, it.name, it.unique) }
        }

        return SchemaDifferenceReport(differences, missingIndexes)
    }

    /**
     * The statements that make the database as the code has it, in the order to run them. Dropping a column is left out
     * unless [allowDestructive].
     */
    fun plan(report: SchemaDifferenceReport, allowDestructive: Boolean = false, tables: List<Table<*>> = Tables.all): List<String> {
        val statements = mutableListOf<String>()
        for (difference in report.tables) {
            val table = tables.first { it.tableName == difference.tableName }
            if (difference.missing) {
                statements += Schema.createTableSql(table)
                continue
            }
            difference.addColumns.forEach { statements += Schema.addColumnSql(table, it.expected!!) }
            difference.updateColumns.forEach { statements += Schema.modifyColumnSql(table, it.expected!!) }
            if (allowDestructive) difference.deleteColumns.forEach { statements += Schema.dropColumnSql(table, it.columnName) }
        }
        for (missing in report.missingIndexes) {
            val table = tables.first { it.tableName == missing.tableName }
            statements += Schema.createIndexSql(table, table.indexes.first { it.name == missing.indexName })
        }
        return statements
    }

    /** Runs [plan]. Each statement is committed by the database as it is run, as DDL is, so a failure part way leaves the rest to a next run. */
    suspend fun apply(db: Database, report: SchemaDifferenceReport, allowDestructive: Boolean = false, tables: List<Table<*>> = Tables.all) {
        for (statement in plan(report, allowDestructive, tables)) db.execute(statement)
    }
}
