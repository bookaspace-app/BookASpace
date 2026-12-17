package app.bookaspace.fbs.data.legacy

import app.bookaspace.fbs.data.IntEnum
import java.math.BigDecimal
import java.sql.PreparedStatement
import java.sql.Types
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * How values go to the database and come back, which is where the rules about what is stored are kept:
 *
 * - A [UUID] is its lower case hyphenated text, in a `varchar(36)`.
 * - An [Instant], [OffsetDateTime] or [ZonedDateTime] is the UTC wall clock time, in a `datetime`. It goes to the driver
 *   as a [LocalDateTime], so the driver, whose idea of the time zone is that of the JVM, never converts anything. A
 *   `datetime` column has whole seconds, and the server rounds what it is given to them: the microseconds are sent, as
 *   MySqlConnector sent them, and left to the server. `datetime(6)` keeps the microseconds, and anything finer than that is cut off.
 * - An [IntEnum] is its [IntEnum.value].
 * - Text, numbers and booleans are themselves.
 *
 * Anything else is refused, as a type that could mean different things should not be left to the driver to choose: in
 * particular a [LocalDateTime], [java.util.Date] or [java.sql.Timestamp] has no zone for the instant it is.
 */
internal object JdbcTypes {
    fun bind(statement: PreparedStatement, index: Int, value: Any?) {
        when (value) {
            null -> statement.setNull(index, Types.NULL)
            is String -> statement.setString(index, value)
            is Int -> statement.setInt(index, value)
            is Long -> statement.setLong(index, value)
            is Boolean -> statement.setBoolean(index, value)
            is UUID -> statement.setString(index, value.toString())
            is Instant -> statement.setObject(index, toStored(value))
            is OffsetDateTime -> statement.setObject(index, toStored(value.toInstant()))
            is ZonedDateTime -> statement.setObject(index, toStored(value.toInstant()))
            is IntEnum -> statement.setInt(index, value.value)
            is Short -> statement.setShort(index, value)
            is Byte -> statement.setByte(index, value)
            is Double -> statement.setDouble(index, value)
            is Float -> statement.setFloat(index, value)
            is BigDecimal -> statement.setBigDecimal(index, value)
            is ByteArray -> statement.setBytes(index, value)
            else -> throw IllegalArgumentException(describeRefusal(value))
        }
    }

    /** The value that a `datetime` or `datetime(6)` holds for this instant: UTC, with no finer than microseconds. */
    fun toStored(instant: Instant): LocalDateTime = LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC)

    fun fromStored(stored: LocalDateTime): Instant = stored.toInstant(ZoneOffset.UTC)

    private fun describeRefusal(value: Any): String =
        when (value) {
            is LocalDateTime, is java.util.Date -> "A ${value::class.simpleName} has no time zone, so it can't be stored as an instant: pass an Instant."
            is Enum<*> -> "${value::class.simpleName} is an enum that is not an IntEnum, so it is not known what to store: implement IntEnum."
            is Map<*, *> -> "A Map can't be a parameter. Named parameters are given as the one Map argument: db.query(sql, mapOf(\"id\" to id)) { ... }."
            else -> "A ${value::class.qualifiedName} can't be a statement parameter."
        }
}
