package app.bookaspace.tenancy

import java.time.DateTimeException
import java.time.ZoneId

/** The calling code of a country, without the plus. */
val CALLING_CODE = Regex("[0-9]{1,4}")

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
