package app.bookaspace.fbs.config

import java.time.Duration

/** Reads the text form of .NET's `TimeSpan`, which is how durations are written in configuration. */
internal object TimeSpans {
    private val daysOnly = Regex("""^\s*(-)?(\d+)\s*$""")
    private val clock = Regex("""^\s*(-)?(?:(\d+)\.)?(\d+):(\d+)(?::(\d+)(?:\.(\d{1,7}))?)?\s*$""")

    /**
     * `[-][d.]hh:mm[:ss[.fffffff]]`, or a plain number of days. Hours are 0 to 23, and minutes and seconds 0 to 59, as
     * `TimeSpan.Parse` takes them.
     *
     * @throws IllegalArgumentException if it is not one of those.
     */
    fun parse(text: String): Duration {
        daysOnly.matchEntire(text)?.let { match ->
            val days = Duration.ofDays(match.groupValues[2].toLong())
            return if (match.groupValues[1].isEmpty()) days else days.negated()
        }

        val match = clock.matchEntire(text) ?: throw IllegalArgumentException("Not a time span: '$text'")
        val (sign, days, hours, minutes, seconds, fraction) = match.destructured
        val h = hours.toLong()
        val m = minutes.toLong()
        val s = seconds.ifEmpty { "0" }.toLong()
        require(h <= 23 && m <= 59 && s <= 59) { "Out of range for a time span: '$text'" }
        val nanos = fraction.padEnd(7, '0').toLong() * 100

        val duration =
            Duration.ofDays(days.ifEmpty { "0" }.toLong())
                .plusHours(h)
                .plusMinutes(m)
                .plusSeconds(s)
                .plusNanos(nanos)
        return if (sign.isEmpty()) duration else duration.negated()
    }
}
