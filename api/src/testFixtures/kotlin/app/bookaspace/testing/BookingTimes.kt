package app.bookaspace.testing

import java.time.format.DateTimeFormatter
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** The times the booking tests use: days from now, in Singapore time. */
object BookingTimes {
    val SINGAPORE: ZoneOffset = ZoneOffset.ofHours(8)

    /** Midnight (Singapore time) a number of days from now. */
    fun midnight(daysFromNow: Int): OffsetDateTime {
        val today = OffsetDateTime.now(ZoneOffset.UTC).withOffsetSameInstant(SINGAPORE)
        return OffsetDateTime.of(today.year, today.monthValue, today.dayOfMonth, 0, 0, 0, 0, SINGAPORE).plusDays(daysFromNow.toLong())
    }

    /** As the API reads and writes it: `2026-01-02T03:04:05+08:00`. */
    fun json(time: OffsetDateTime): String = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(time)
}
