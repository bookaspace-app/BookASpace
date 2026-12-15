package app.bookaspace.fbs.auth.clerk

import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Checks that a webhook came from Clerk, which sends them with Svix: each is signed, with a secret only Clerk and we have, over
 * its ID, the time it was sent and its body, so none of those can be changed, and one that is old is not accepted.
 */
object SvixSignature {
    private const val SECRET_PREFIX = "whsec_"

    /** `DateTimeOffset.FromUnixTimeSeconds` accepts years 1 to 9999 and throws outside them. */
    private const val MIN_SECONDS = -62135596800L
    private const val MAX_SECONDS = 253402300799L

    val tolerance: Duration = Duration.ofMinutes(5)

    /**
     * @param secret The signing secret, `whsec_` and then base64.
     * @param id The `svix-id` header.
     * @param timestamp The `svix-timestamp` header: seconds since 1970.
     * @param signatures The `svix-signature` header: `v1,<base64>`, and more of them, separated by spaces, while the secret is being changed.
     * @param body The body exactly as it was received.
     */
    fun isValid(secret: String, id: String?, timestamp: String?, signatures: String?, body: String, now: Instant): Boolean {
        val seconds = timestamp?.trim()?.toLongOrNull()
        if (id.isNullOrEmpty() || signatures.isNullOrEmpty() || seconds == null) return false
        require(seconds in MIN_SECONDS..MAX_SECONDS) { "Valid values are between $MIN_SECONDS and $MAX_SECONDS, inclusive. (Parameter 'seconds')" }

        // Too old or too new, which stops a webhook that was caught being sent again later
        val age = Duration.between(Instant.ofEpochSecond(seconds), now)
        if (age > tolerance || age < tolerance.negated()) return false

        val key = fromBase64(if (secret.startsWith(SECRET_PREFIX)) secret.substring(SECRET_PREFIX.length) else secret) ?: return false

        val expected = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal("$id.$timestamp.$body".toByteArray(Charsets.UTF_8))
        }
        for (candidate in signatures.split(' ').filter { it.isNotEmpty() }) {
            val parts = candidate.split(',', limit = 2)
            if (parts.size != 2 || parts[0] != "v1") continue

            // Not one of ours, if it is not base64
            val signature = fromBase64(parts[1]) ?: continue
            if (MessageDigest.isEqual(expected, signature)) return true
        }

        return false
    }

    /** `Convert.FromBase64String`: white space is ignored, and the padding has to be right. Null where that throws `FormatException`. */
    private fun fromBase64(text: String): ByteArray? {
        val clean = text.filter { it != ' ' && it != '\t' && it != '\r' && it != '\n' }
        if (clean.length % 4 != 0) return null
        return try {
            Base64.getDecoder().decode(clean)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
