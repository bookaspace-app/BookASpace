package app.bookaspace.fbs.auth

import io.ktor.http.HttpStatusCode
import app.bookaspace.fbs.http.clientScheme
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.host
import io.ktor.server.request.port
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The key that cookies are encrypted and signed with (AES-256-GCM does both), which ASP.NET kept in the Data Protection key ring. By default that
 * lived inside the container and was regenerated on every redeploy, logging everyone out, so `DataProtection:KeysPath` points at a persistent volume to
 * keep sessions across deploys: the key is made the first time and read from then on. Without it the key is made for this run and nobody keeps it.
 */
class CookieKey private constructor(internal val bytes: ByteArray) {
    companion object {
        private const val FILE = "fbs-cookie-key.txt"

        /** A key that only this run knows. */
        fun ephemeral(): CookieKey = CookieKey(ByteArray(32).also { SecureRandom().nextBytes(it) })

        /** The key in [keysPath], made if there is none yet (two instances starting together end up with the same one). */
        fun persisted(keysPath: String): CookieKey {
            val directory = Path.of(keysPath)
            Files.createDirectories(directory)
            val file = directory.resolve(FILE)
            if (!Files.exists(file)) {
                val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val temporary = Files.createTempFile(directory, "key", ".tmp")
                try {
                    try {
                        Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
                    } catch (_: UnsupportedOperationException) {
                    }
                    Files.writeString(temporary, Base64.getEncoder().encodeToString(fresh), StandardOpenOption.TRUNCATE_EXISTING)
                    // Whoever gets there first keeps theirs
                    try {
                        Files.move(temporary, file)
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                    }
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }

            return CookieKey(Base64.getDecoder().decode(Files.readString(file).trim()))
        }
    }
}

/**
 * The cookie scheme: who has signed in, kept in a cookie that is encrypted and signed, so that it says what it says and can't be read or made up.
 *
 * `Set-Cookie: .AspNetCore.Cookies=…; expires=…; max-age=86399; path=/; samesite=lax; httponly` for a day (sliding: a cookie that is more than half
 * used is given a new day when it is used), and in production `domain=.bookaspace.app; secure`. A request with no cookie, or one that can't be
 * read, is not signed in, and is refused with a 401 that has a `Location` (ASP.NET's redirect to a login page that is never followed: the
 * status is what the app reads).
 */
class CookieAuthentication(
    private val key: CookieKey,
    private val clock: Clock = Clock.systemUTC(),
    private val validFor: Duration = Duration.ofDays(1),
    private val domain: String? = null,
    private val secure: Boolean = false,
) : AuthScheme {
    override val name: String get() = NAME

    private val random = SecureRandom()

    override suspend fun authenticate(call: ApplicationCall): AuthResult {
        val value = call.request.cookies[COOKIE_NAME, io.ktor.http.CookieEncoding.RAW] ?: return AuthResult.NoResult
        val ticket = open(value) ?: return AuthResult.NoResult
        val now = clock.instant()
        if (!ticket.expires.isAfter(now)) return AuthResult.NoResult
        val principal = Principal(NAME, ticket.claims)
        // Sliding: more than half of it used
        val renewal: (suspend (ApplicationCall) -> Unit)? =
            if (Duration.between(ticket.issued, now) > validFor.dividedBy(2)) { c -> signIn(c, ticket.claims) } else null
        return AuthResult.Success(principal, renewal)
    }

    override suspend fun challenge(call: ApplicationCall, failure: AuthResult.Failure?) {
        redirectStatus(call, 401, "/Account/Login")
    }

    override suspend fun forbid(call: ApplicationCall) {
        redirectStatus(call, 403, "/Account/AccessDenied")
    }

    private suspend fun redirectStatus(call: ApplicationCall, status: Int, path: String) {
        val request = call.request
        val host = request.headers["Host"] ?: "${request.host()}:${request.port()}"
        val scheme = call.clientScheme
        call.response.header("Location", "$scheme://$host$path?ReturnUrl=" + URLEncoder.encode(request.uri, Charsets.UTF_8))
        call.respond(HttpStatusCode.fromValue(status))
    }

    /** Signs in: sets the cookie. The response is the endpoint's, which is `204` if it sends nothing else. */
    fun signIn(call: ApplicationCall, claims: List<Pair<String, String>>) {
        val now = clock.instant()
        val ticket = Ticket(claims, now, now.plus(validFor))
        val expires = now.plus(validFor)
        write(call, seal(ticket), expires)
    }

    /** Signs out: the cookie is made to expire. */
    fun signOut(call: ApplicationCall) {
        write(call, "", Instant.EPOCH)
    }

    private fun write(call: ApplicationCall, value: String, expires: Instant) {
        val text = StringBuilder()
        text.append(COOKIE_NAME).append('=').append(value)
        text.append("; expires=").append(httpDate(expires))
        if (expires != Instant.EPOCH) text.append("; max-age=").append(validFor.seconds - 1)
        if (domain != null) text.append("; domain=").append(domain)
        text.append("; path=/")
        if (secure) text.append("; secure")
        text.append("; samesite=lax; httponly")
        call.response.header("Cache-Control", "no-cache,no-store")
        call.response.header("Expires", "Thu, 01 Jan 1970 00:00:00 GMT")
        call.response.header("Pragma", "no-cache")
        call.response.header("Set-Cookie", text.toString())
    }

    private class Ticket(val claims: List<Pair<String, String>>, val issued: Instant, val expires: Instant)

    private fun seal(ticket: Ticket): String {
        val json =
            JsonObject(
                mapOf(
                    "c" to JsonArray(ticket.claims.map { JsonArray(listOf(JsonPrimitive(it.first), JsonPrimitive(it.second))) }),
                    "i" to JsonPrimitive(ticket.issued.epochSecond),
                    "e" to JsonPrimitive(ticket.expires.epochSecond),
                ),
            ).toString().toByteArray(Charsets.UTF_8)
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.bytes, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(AAD)
        val encrypted = cipher.doFinal(json)
        val out = ByteBuffer.allocate(nonce.size + encrypted.size).put(nonce).put(encrypted).array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out)
    }

    private fun open(value: String): Ticket? =
        try {
            val bytes = Base64.getUrlDecoder().decode(value)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.bytes, "AES"), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(AAD)
            val json = Json.parseToJsonElement(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)).jsonObject
            Ticket(
                json.getValue("c").jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.content },
                Instant.ofEpochSecond(json.getValue("i").jsonPrimitive.long),
                Instant.ofEpochSecond(json.getValue("e").jsonPrimitive.long),
            )
        } catch (_: Exception) {
            // Not ours, or changed, or made with another key
            null
        }

    companion object {
        const val NAME = "Cookies"
        const val COOKIE_NAME = ".AspNetCore.Cookies"
        private val AAD = "Fbs.WebApi.cookie.v1".toByteArray()
        private val HTTP_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

        fun httpDate(instant: Instant): String = HTTP_DATE.format(instant)
    }
}
