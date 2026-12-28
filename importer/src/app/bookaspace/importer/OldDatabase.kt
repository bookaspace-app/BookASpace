package app.bookaspace.importer

import app.bookaspace.config.DatabaseSettings
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Properties
import java.util.UUID

/** Why one row can not be imported: it goes in the report, and the run goes on. */
class Rejected(val reason: String) : Exception(reason)

/** One row of the old database, by the old column names. Reading a column the row can not have is a [Rejected]. */
class SourceRow(private val values: Map<String, Any?>) {
    fun text(column: String): String = textOrNull(column) ?: throw Rejected("$column is empty")

    fun textOrNull(column: String): String? = values.getValue(column) as String?

    fun id(column: String): UUID = idOrNull(column) ?: throw Rejected("$column is empty")

    fun idOrNull(column: String): UUID? =
        textOrNull(column)?.let { text -> runCatching { UUID.fromString(text) }.getOrElse { throw Rejected("$column is not an ID") } }

    fun int(column: String): Int = (values.getValue(column) as Number?)?.toInt() ?: throw Rejected("$column is empty")

    fun bool(column: String): Boolean =
        when (val value = values.getValue(column)) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            else -> throw Rejected("$column is empty")
        }

    /** The old datetime columns hold UTC, in the seconds or microseconds the column has. */
    fun instant(column: String): Instant = instantOrNull(column) ?: throw Rejected("$column is empty")

    fun instantOrNull(column: String): Instant? =
        when (val value = values.getValue(column)) {
            null -> null
            is LocalDateTime -> value.toInstant(ZoneOffset.UTC)
            is Timestamp -> value.toLocalDateTime().toInstant(ZoneOffset.UTC)
            else -> throw Rejected("$column is not a date and time")
        }
}

/**
 * The old database, read and never written: one connection, in one transaction at repeatable read, so every table is read as it was when the run began.
 * The SQL is what the importer passes in, as constants, and [rows] refuses anything that is not a SELECT. Plain JDBC: the old schema has no table objects.
 *
 * Where the server can (MySQL) the transaction is also read-only, so the server refuses a write. TiDB can not: it accepts `SET TRANSACTION READ ONLY` only as
 * a no-op, and so [serverEnforcesReadOnly] is false there, and what keeps the old database safe is the SELECT-only code and a login that can only read.
 */
class OldDatabase(source: DatabaseSettings) : AutoCloseable {
    // Times are read as the UTC they were written in, whatever time zone this JVM has
    private val connection: Connection =
        DriverManager.getConnection(
            source.url,
            Properties().apply {
                source.user?.let { setProperty("user", it) }
                source.password?.let { setProperty("password", it) }
                setProperty("connectionTimeZone", "UTC")
                setProperty("forceConnectionTimeZoneToSession", "true")
            },
        )

    val serverEnforcesReadOnly: Boolean

    init {
        connection.autoCommit = false
        serverEnforcesReadOnly =
            try {
                connection.createStatement().use { it.execute("SET SESSION TRANSACTION READ ONLY") }
                val on = connection.createStatement().use { statement -> statement.executeQuery("SELECT @@session.transaction_read_only").use { it.next() && it.getInt(1) == 1 } }
                if (!on) {
                    connection.close()
                    throw IllegalStateException("The old database accepted a read-only transaction but did not start one, so nothing is read from it.")
                }
                true
            } catch (_: SQLException) {
                false
            }
        connection.transactionIsolation = Connection.TRANSACTION_REPEATABLE_READ
    }

    /** Every row [select] gives. It has to be a SELECT. */
    fun rows(select: String): List<SourceRow> {
        require(select.trimStart().startsWith("SELECT ")) { "Only SELECT is run on the old database." }
        try {
            connection.createStatement().use { statement ->
                statement.executeQuery(select).use { results ->
                    val columns = (1..results.metaData.columnCount).map { results.metaData.getColumnLabel(it) }
                    val rows = mutableListOf<SourceRow>()
                    while (results.next()) rows += SourceRow(columns.associateWith { results.getObject(it) })
                    return rows
                }
            }
        } catch (e: SQLException) {
            throw IllegalStateException("The old database could not be read (${select.substringAfter(" FROM ").substringBefore(' ')}): SQL state ${e.sqlState}, code ${e.errorCode}. Is it the old BookASpace database?", e)
        }
    }

    override fun close() {
        try {
            connection.rollback()
        } finally {
            connection.close()
        }
    }
}
