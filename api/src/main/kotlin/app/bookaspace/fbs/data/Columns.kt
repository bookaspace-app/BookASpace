package app.bookaspace.fbs.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.api.RowApi

/*
 * The column types the stored values are fixed by (the cut-over contract: the schema and what is in it are what the .NET API made). Exposed's own are
 * different: `uuid()` is `BINARY(16)`, `datetime()` / `timestamp()` are `DATETIME(6)` and `enumeration()` is by ordinal. Use these in a table:
 *
 *     val id = uuidText("Id")                      // varchar(36), lower-case hyphenated
 *     val start = instant("StartUtc")              // datetime, the UTC wall clock; instant("At", fractional = true) is datetime(6)
 *     val status = intEnum<TenantStatus>("Status") // int, the IntEnum's value
 */

/** A [UUID] as its lower-case hyphenated text, in a `varchar(36)`. */
fun Table.uuidText(name: String): Column<UUID> = registerColumn(name, UuidTextColumnType())

/**
 * An [Instant] as the UTC wall clock time of a `datetime`, or with [fractional] of a `datetime(6)`, whatever the time zone of the JVM or the server. It goes to
 * the driver as a [LocalDateTime] so that nothing converts it. A `datetime` has whole seconds and the server rounds to them (what MySqlConnector did: it sent the
 * microseconds and left the rounding to the server); anything finer than microseconds is cut off.
 */
fun Table.instant(name: String, fractional: Boolean = false): Column<Instant> = registerColumn(name, UtcDateTimeColumnType(fractional))

/** An enum stored as the integer it has in the .NET enum, in an `int`. */
inline fun <reified E> Table.intEnum(name: String): Column<E> where E : Enum<E>, E : IntEnum = registerColumn(name, IntEnumColumnType(enumValues<E>()))

class UuidTextColumnType : ColumnType<UUID>() {
    override fun sqlType(): String = "VARCHAR(36)"

    override fun valueFromDB(value: Any): UUID = when (value) {
        is UUID -> value
        else -> UUID.fromString(value.toString())
    }

    override fun notNullValueToDB(value: UUID): Any = value.toString()

    override fun nonNullValueToString(value: UUID): String = "'$value'"
}

class UtcDateTimeColumnType(private val fractional: Boolean) : ColumnType<Instant>() {
    override fun sqlType(): String = if (fractional) "DATETIME(6)" else "DATETIME"

    override fun valueFromDB(value: Any): Instant = when (value) {
        is LocalDateTime -> value.toInstant(ZoneOffset.UTC)
        is Instant -> value
        else -> LocalDateTime.parse(value.toString().replace(' ', 'T')).toInstant(ZoneOffset.UTC)
    }

    override fun readObject(rs: RowApi, index: Int): Any? = rs.getObject(index, LocalDateTime::class.java)

    override fun notNullValueToDB(value: Instant): Any = LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC)

    override fun nonNullValueToString(value: Instant): String = "'" + notNullValueToDB(value).toString().replace('T', ' ') + "'"

    override fun equals(other: Any?): Boolean = super.equals(other) && (other as UtcDateTimeColumnType).fractional == fractional

    override fun hashCode(): Int = 31 * super.hashCode() + fractional.hashCode()
}

class IntEnumColumnType<E>(private val values: Array<E>) : ColumnType<E>() where E : Enum<E>, E : IntEnum {
    override fun sqlType(): String = "INT"

    override fun valueFromDB(value: Any): E {
        val stored = (value as Number).toInt()
        return values.firstOrNull { it.value == stored } ?: throw IllegalStateException("${values.first().declaringJavaClass.simpleName} has no member with the stored value $stored.")
    }

    override fun notNullValueToDB(value: E): Any = value.value

    override fun nonNullValueToString(value: E): String = value.value.toString()
}
