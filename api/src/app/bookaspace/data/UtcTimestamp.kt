package app.bookaspace.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.datetime.InstantColumnType
import org.jetbrains.exposed.v1.core.statements.api.RowApi

/**
 * A moment kept as a UTC `DATETIME(6)`: the same column, and written the same, as Exposed's own `timestamp`. It is read differently. Exposed reads a
 * `java.sql.Timestamp`, for which the driver makes a `GregorianCalendar` for every value, and that was a quarter of what listing bookings allocated. The column
 * holds the time in UTC (`connectionTimeZone` in [Database]), so it can be read as it is written there, without a calendar or the machine's time zone.
 */
private class UtcTimestampColumnType : InstantColumnType<Instant>() {
    override fun toInstant(value: Instant): kotlin.time.Instant = value.toKotlinInstant()

    override fun fromInstant(instant: kotlin.time.Instant): Instant = instant.toJavaInstant()

    override fun readObject(rs: RowApi, index: Int): Any? = rs.getObject(index, LocalDateTime::class.java, this)

    override fun valueFromDB(value: Any): Instant = if (value is LocalDateTime) value.toInstant(ZoneOffset.UTC) else super.valueFromDB(value)
}

/** A column for a moment, in UTC. Use this and not Exposed's `timestamp`, which is a lot slower to read. */
fun Table.timestamp(name: String): Column<Instant> = registerColumn(name, UtcTimestampColumnType())
