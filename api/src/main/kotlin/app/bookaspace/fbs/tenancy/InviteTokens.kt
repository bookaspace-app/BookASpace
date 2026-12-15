package app.bookaspace.fbs.tenancy

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

object InviteTokens {
    private val random = SecureRandom()

    /** A token nobody could guess, 256 bits of it, in a form that is safe in an address. */
    fun generate(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { random.nextBytes(it) })

    /** What is kept of a token. It is random enough that a fast hash is enough, and it can't be turned back into the token. */
    fun hash(token: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))
}
