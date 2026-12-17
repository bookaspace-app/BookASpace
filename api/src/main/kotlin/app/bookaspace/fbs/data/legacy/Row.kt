package app.bookaspace.fbs.data.legacy

import app.bookaspace.fbs.data.IntEnum
import app.bookaspace.fbs.data.intEnumOf
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * A row of a result, being read by a mapper. Columns are found by name (as in `SELECT ... AS name`), or by their
 * position in the select list, counted from 1.
 *
 * The `...OrNull` functions are for columns that may be null, and the others fail when it is: a null that the code
 * didn't expect is a bug to find, not a default to carry on with. The row is only valid inside the mapper, which must
 * not keep it.
 *
 * ```
 * db.query("SELECT Id, Name, Group FROM Facility WHERE TenantId = ?", tenantId) { row ->
 *     Pair(row.uuid("Id"), row.stringOrNull("Group"))
 * }
 * ```
 */
class Row internal constructor(private val resultSet: ResultSet) {
    private fun index(label: String): Int = resultSet.findColumn(label)

    private fun <T : Any> notNull(label: Any, value: T?): T =
        value ?: throw IllegalStateException("Column $label is null, and was read as if it can't be.")

    /** The value of a column of a table: `row[Bookings.startUtc]`, as the table's [Table.read] takes entities from rows. */
    operator fun <V> get(column: Column<*, V>): V = column.read(this)

    // Text

    fun stringOrNull(label: String): String? = resultSet.getString(label)

    fun stringOrNull(column: Int): String? = resultSet.getString(column)

    fun string(label: String): String = notNull(label, stringOrNull(label))

    fun string(column: Int): String = notNull(column, stringOrNull(column))

    // Numbers and booleans

    fun intOrNull(label: String): Int? = intOrNull(index(label))

    fun intOrNull(column: Int): Int? = resultSet.getInt(column).let { if (resultSet.wasNull()) null else it }

    fun int(label: String): Int = notNull(label, intOrNull(label))

    fun int(column: Int): Int = notNull(column, intOrNull(column))

    fun longOrNull(label: String): Long? = longOrNull(index(label))

    fun longOrNull(column: Int): Long? = resultSet.getLong(column).let { if (resultSet.wasNull()) null else it }

    fun long(label: String): Long = notNull(label, longOrNull(label))

    fun long(column: Int): Long = notNull(column, longOrNull(column))

    fun doubleOrNull(label: String): Double? = doubleOrNull(index(label))

    fun doubleOrNull(column: Int): Double? = resultSet.getDouble(column).let { if (resultSet.wasNull()) null else it }

    fun double(label: String): Double = notNull(label, doubleOrNull(label))

    fun double(column: Int): Double = notNull(column, doubleOrNull(column))

    fun bigDecimalOrNull(label: String): BigDecimal? = resultSet.getBigDecimal(label)

    fun boolean(label: String): Boolean = notNull(label, booleanOrNull(label))

    fun boolean(column: Int): Boolean = notNull(column, booleanOrNull(column))

    fun booleanOrNull(label: String): Boolean? = booleanOrNull(index(label))

    fun booleanOrNull(column: Int): Boolean? = resultSet.getBoolean(column).let { if (resultSet.wasNull()) null else it }

    // Ids

    fun uuidOrNull(label: String): UUID? = stringOrNull(label)?.let(UUID::fromString)

    fun uuidOrNull(column: Int): UUID? = stringOrNull(column)?.let(UUID::fromString)

    fun uuid(label: String): UUID = notNull(label, uuidOrNull(label))

    fun uuid(column: Int): UUID = notNull(column, uuidOrNull(column))

    // Times: the UTC wall clock time that a datetime holds is the instant it means

    fun instantOrNull(label: String): Instant? = instantOrNull(index(label))

    fun instantOrNull(column: Int): Instant? =
        resultSet.getObject(column, LocalDateTime::class.java)?.let(JdbcTypes::fromStored)

    fun instant(label: String): Instant = notNull(label, instantOrNull(label))

    fun instant(column: Int): Instant = notNull(column, instantOrNull(column))

    /** The same instant with a zero offset, for what is written out with one. */
    fun offsetDateTimeOrNull(label: String): OffsetDateTime? = instantOrNull(label)?.atOffset(ZoneOffset.UTC)

    fun offsetDateTime(label: String): OffsetDateTime = notNull(label, offsetDateTimeOrNull(label))

    // Enums, by the integer they are stored as

    fun <E> intEnumOrNull(label: String, of: (Int) -> E): E? where E : Enum<E>, E : IntEnum = intOrNull(label)?.let(of)

    fun <E> intEnum(label: String, of: (Int) -> E): E where E : Enum<E>, E : IntEnum = of(int(label))

    inline fun <reified E> intEnum(label: String): E where E : Enum<E>, E : IntEnum = intEnum(label) { intEnumOf<E>(it) }

    inline fun <reified E> intEnumOrNull(label: String): E? where E : Enum<E>, E : IntEnum = intEnumOrNull(label) { intEnumOf<E>(it) }
}
