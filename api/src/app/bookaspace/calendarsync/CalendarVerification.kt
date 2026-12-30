package app.bookaspace.calendarsync

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.HexFormat

/**
 * The code an admin reads out of their calendar to show they can see it. The code is written on the event,
 * and only a hash of it is kept here.
 */
object CalendarVerification {
    /** How the event is named: this, then the code, so it can be read off the calendar. */
    const val SUMMARY_PREFIX = "BookASpace "

    /** How long the code is accepted for. */
    val lifetime: Duration = Duration.ofMinutes(15)

    // No 0, 1, i, l or o, so a code read off a calendar is not mistaken for another
    private const val ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz"

    private val random = SecureRandom()

    /** The same event is reused for every attempt, and the id is one Google Calendar allows. */
    fun eventId(tenantId: java.util.UUID): String = "bookaspacecheck" + tenantId.toString().replace("-", "")

    fun newCode(): String {
        val bytes = ByteArray(8).also { random.nextBytes(it) }
        return String(CharArray(bytes.size) { ALPHABET[(bytes[it].toInt() and 0xff) % ALPHABET.length] })
    }

    fun hash(code: String): String = HexFormat.of().formatHex(sha256(normalize(code)))

    fun matches(storedHash: String?, code: String): Boolean {
        if (storedHash == null || storedHash.length != 64) return false

        val stored =
            try {
                HexFormat.of().parseHex(storedHash)
            } catch (_: IllegalArgumentException) {
                return false
            }

        return MessageDigest.isEqual(stored, sha256(normalize(code)))
    }

    fun normalize(code: String): String = code.trim().lowercase()

    private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
}
