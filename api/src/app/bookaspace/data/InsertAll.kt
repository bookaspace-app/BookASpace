package app.bookaspace.data

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert

/**
 * Adds all [rows] in one round trip: the driver sends the batch as one `INSERT` with many rows (`rewriteBatchedStatements`, see [Database]). If the database
 * refuses one of them, it refuses them all. The rows have their IDs already, so none are asked for.
 */
fun <T : Table, E> T.insertAll(rows: Collection<E>, write: UpdateBuilder<*>.(E) -> Unit) {
    if (rows.isNotEmpty()) batchInsert(rows, shouldReturnGeneratedValues = false) { write(it) }
}
