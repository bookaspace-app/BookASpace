package app.bookaspace.fbs.tenancy

import java.time.DateTimeException
import java.time.ZoneId

object TimeZones {
    /** Whether this server knows the time zone, which is what times are converted with. */
    fun isKnown(id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        return try {
            ZoneId.of(id.trim())
            true
        } catch (_: DateTimeException) {
            false
        }
    }
}
