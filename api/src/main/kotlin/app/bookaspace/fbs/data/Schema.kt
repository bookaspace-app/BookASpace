package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.entities.Tables
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.SchemaUtils

/** The tables, as Exposed makes them from the table objects in `data.entities`, which are the one place the schema is declared. */
object Schema {
    /** Creates every table that is not there yet, with its indexes. To bring a database up to date see [Migration]. */
    suspend fun createAll(db: Database, tables: List<Table> = Tables.all) {
        db.transaction { SchemaUtils.create(*tables.toTypedArray()) }
    }

    /** The statement to make a database, for the migrator and the tests. */
    fun createDatabaseSql(name: String): String = "CREATE DATABASE IF NOT EXISTS ${quote(name)}"

    fun dropDatabaseSql(name: String): String = "DROP DATABASE IF EXISTS ${quote(name)}"

    private fun quote(identifier: String): String = "`" + identifier.replace("`", "``") + "`"
}
