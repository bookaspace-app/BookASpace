package app.bookaspace.fbs.data

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Changes the row that [where] finds, or adds it if there is none: what every repository's `save` does. Not Exposed's `upsert`, because on MySQL that matches
 * on any unique key, so a row whose ID is new but whose slug is taken would take over the row that has the slug, and change its ID.
 */
fun <T : Table> T.saveWhere(where: () -> Op<Boolean>, write: (UpdateBuilder<*>) -> Unit) {
    if (update({ where() }) { write(it) } == 0) insert { write(it) }
}
