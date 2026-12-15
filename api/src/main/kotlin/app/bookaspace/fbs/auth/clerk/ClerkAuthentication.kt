package app.bookaspace.fbs.auth.clerk

import app.bookaspace.fbs.auth.AuthResult
import app.bookaspace.fbs.auth.AuthScheme
import app.bookaspace.fbs.auth.Principal
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.telemetry.tags
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Signing in with Clerk: the API accepts the session token the browser gets from Clerk as a bearer token, and checks it against Clerk's keys.
 *
 * The checks are those of the C# `JwtBearer` setup, and what it answers with: the signature (RS256 and nothing else, so `none` and `HS256` are
 * refused), the lifetime (30 seconds of clock skew, an `exp` is required), the issuer, and then that its `azp` is one of
 * [ClerkOptions.authorizedParties] and that it is for somebody (`sub`). Clerk session tokens have no audience. A key is not looked for in the claims.
 * A token that is refused is counted by why ([FbsMetrics.authFailures]), and the 401 says why in `WWW-Authenticate`, as JwtBearer does:
 *
 * ```
 * Bearer                                                      no token
 * Bearer error="invalid_token"                                not a token, or not for this app
 * Bearer error="invalid_token", error_description="The token expired at '12/15/2026 01:53:59'"
 * ```
 *
 * Clerk's keys are fetched from its Frontend API and kept for an hour (a token signed with a key that isn't there asks for them again, but not more
 * than every 30 seconds), or read from [ClerkOptions.jwksJson].
 */
class ClerkAuthentication(
    private val options: ClerkOptions,
    private val http: HttpClient,
    private val metrics: FbsMetrics,
    private val clock: Clock = Clock.systemUTC(),
) : AuthScheme {
    override val name: String get() = SCHEME

    private val issuer: String = options.issuer!!.trimEnd('/')
    private val keys = KeyStore()

    override suspend fun authenticate(call: ApplicationCall): AuthResult {
        val header = call.request.headers["Authorization"] ?: return AuthResult.NoResult
        val space = header.indexOf(' ')
        if (space < 0 || !header.substring(0, space).equals("Bearer", ignoreCase = true)) return AuthResult.NoResult
        val token = header.substring(space + 1).trim()
        if (token.isEmpty()) return AuthResult.NoResult

        return when (val result = validate(token)) {
            is Validated.Valid -> {
                val principal = result.principal
                val azp = principal.claim("azp")
                if (azp == null || options.authorizedParties.none { it.equals(azp, ignoreCase = true) }) {
                    metrics.authFailures.add(1, tags("reason" to "azp"))
                    AuthResult.Failure("azp", "Bearer error=\"invalid_token\"")
                } else if (principal.claim("sub").isNullOrEmpty()) {
                    metrics.authFailures.add(1, tags("reason" to "subject"))
                    AuthResult.Failure("subject", "Bearer error=\"invalid_token\"")
                } else {
                    AuthResult.Success(principal)
                }
            }
            is Validated.Invalid -> {
                // Why it was refused is one of ours, never what the token says
                metrics.authFailures.add(1, tags("reason" to result.reason))
                val challenge =
                    if (result.description == null) "Bearer error=\"invalid_token\"" else "Bearer error=\"invalid_token\", error_description=\"${result.description}\""
                AuthResult.Failure(result.reason, challenge)
            }
        }
    }

    override suspend fun challenge(call: ApplicationCall, failure: AuthResult.Failure?) {
        call.response.header("WWW-Authenticate", failure?.challenge ?: "Bearer")
        call.respond(HttpStatusCode.Unauthorized)
    }

    override suspend fun forbid(call: ApplicationCall) {
        call.respond(HttpStatusCode.Forbidden)
    }

    private sealed interface Validated {
        class Valid(val principal: Principal) : Validated

        class Invalid(val reason: String, val description: String?) : Validated
    }

    private suspend fun validate(token: String): Validated {
        val parts = token.split('.')
        if (parts.size != 3) return Validated.Invalid("invalid", null)
        val header: JsonObject
        val payload: JsonObject
        val signature: ByteArray
        try {
            val decoder = Base64.getUrlDecoder()
            header = Json.parseToJsonElement(String(decoder.decode(parts[0]), Charsets.UTF_8)).jsonObject
            payload = Json.parseToJsonElement(String(decoder.decode(parts[1]), Charsets.UTF_8)).jsonObject
            signature = decoder.decode(parts[2])
        } catch (_: Exception) {
            return Validated.Invalid("invalid", null)
        }

        // The signature, with only the algorithm that is accepted, and whichever of the keys it was made with
        val signed = "${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII)
        val algorithm = (header["alg"] as? JsonPrimitive)?.content
        if (algorithm != "RS256") return Validated.Invalid("signature", "The signature is invalid")
        // A token that says which key it was made with is checked against that one, and if there is no such key, that is what is wrong with it
        // (`SecurityTokenSignatureKeyNotFoundException`, which is not the same as a signature that doesn't match)
        val kid = (header["kid"] as? JsonPrimitive)?.content
        fun usable(all: List<PublicKey>): List<PublicKey> = if (kid == null) all else all.filter { keys.kidOf(it) == kid }
        var candidates = usable(keys.get())
        var verified = candidates.any { verify(it, signed, signature) }
        if (!verified && keys.refreshable()) {
            candidates = usable(keys.refresh())
            verified = candidates.any { verify(it, signed, signature) }
        }

        if (!verified) {
            // Before the signature, which it is a kind of
            return Validated.Invalid(if (candidates.isEmpty()) "unknown_key" else "signature", "The signature is invalid")
        }

        val now = clock.instant()
        val skew = Duration.ofSeconds(30)
        val exp = (payload["exp"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.let { Instant.ofEpochSecond(it.toLong()) }
            ?: return Validated.Invalid("invalid", "The token has no expiration")
        val nbf = (payload["nbf"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.let { Instant.ofEpochSecond(it.toLong()) }
        if (nbf != null && nbf.isAfter(exp)) return Validated.Invalid("invalid", null)
        if (nbf != null && nbf.isAfter(now.plus(skew))) return Validated.Invalid("not_yet_valid", "The token is not valid before '${DATE.format(nbf)}'")
        if (exp.plus(skew).isBefore(now)) return Validated.Invalid("expired", "The token expired at '${DATE.format(exp)}'")
        val iss = (payload["iss"] as? JsonPrimitive)?.content
        if (iss != issuer) return Validated.Invalid("issuer", "The issuer '${iss ?: ""}' is invalid")

        return Validated.Valid(Principal(SCHEME, claimsOf(payload)))
    }

    /** Names are not mapped to others: a claim is what the token calls it. */
    private fun claimsOf(payload: JsonObject): List<Pair<String, String>> {
        val claims = mutableListOf<Pair<String, String>>()
        for ((name, value) in payload) {
            when (value) {
                is JsonPrimitive -> if (value.isString || value.content != "null") claims += name to value.content
                is JsonArray -> value.forEach { if (it is JsonPrimitive) claims += name to it.content else claims += name to it.toString() }
                else -> claims += name to value.toString()
            }
        }

        return claims
    }

    private fun verify(key: PublicKey, signed: ByteArray, signature: ByteArray): Boolean =
        try {
            Signature.getInstance("SHA256withRSA").run {
                initVerify(key)
                update(signed)
                verify(signature)
            }
        } catch (_: Exception) {
            false
        }

    /** Clerk's keys: read from the settings, or fetched and kept for an hour. */
    private inner class KeyStore {
        private val kids = java.util.Collections.synchronizedMap(java.util.IdentityHashMap<PublicKey, String?>())

        private val lock = Mutex()
        private var cached: List<PublicKey>? = null
        private var fetchedAt: Instant = Instant.MIN
        private val fixed: List<PublicKey>? = options.jwksJson?.takeIf { it.isNotBlank() }?.let { parse(it) }

        suspend fun get(): List<PublicKey> {
            fixed?.let { return it }
            lock.withLock {
                val current = cached
                if (current != null && Duration.between(fetchedAt, clock.instant()) < Duration.ofHours(1)) return current
                return fetch()
            }
        }

        /** A token signed with a key that isn't there asks for the keys again, but not more than this often. */
        fun refreshable(): Boolean = fixed == null && Duration.between(fetchedAt, clock.instant()) >= Duration.ofSeconds(30)

        suspend fun refresh(): List<PublicKey> = lock.withLock { fetch() }

        /** The `kid` the key has in the key set. */
        fun kidOf(key: PublicKey): String? = kids[key]

        private suspend fun fetch(): List<PublicKey> {
            fetchedAt = clock.instant()
            return try {
                val url = options.jwksUrl ?: "$issuer/.well-known/jwks.json"
                val response = http.get(url)
                if (response.status.value !in 200..299) cached ?: emptyList() else parse(response.bodyAsText()).also { cached = it }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                cached ?: emptyList()
            }
        }

        private fun parse(text: String): List<PublicKey> {
            val factory = KeyFactory.getInstance("RSA")
            val decoder = Base64.getUrlDecoder()
            return runCatching { Json.parseToJsonElement(text).jsonObject["keys"]?.jsonArray.orEmpty() }.getOrDefault(emptyList()).mapNotNull { element ->
                runCatching {
                    val jwk = element.jsonObject
                    if (jwk["kty"]?.jsonPrimitive?.content != "RSA") return@runCatching null
                    if (jwk["use"]?.jsonPrimitive?.content?.let { it != "sig" } == true) return@runCatching null
                    factory.generatePublic(
                        RSAPublicKeySpec(
                            BigInteger(1, decoder.decode(jwk.getValue("n").jsonPrimitive.content)),
                            BigInteger(1, decoder.decode(jwk.getValue("e").jsonPrimitive.content)),
                        ),
                    ).also { kids[it] = jwk["kid"]?.jsonPrimitive?.content }
                }.getOrNull()
            }
        }
    }

    companion object {
        const val SCHEME = "Clerk"

        /** As .NET writes a date in the invariant culture. */
        private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC)
    }
}
