package app.bookaspace.auth

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.clerk.ClerkAuthentication
import com.auth0.jwk.JwkException
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.AlgorithmMismatchException
import com.auth0.jwt.exceptions.InvalidClaimException
import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.exceptions.SignatureVerificationException
import com.auth0.jwt.exceptions.TokenExpiredException
import java.security.interfaces.RSAPublicKey
import com.auth0.jwt.interfaces.Payload
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.util.AttributeKey
import app.bookaspace.telemetry.tags
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.session
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.sessions.cookie
import io.ktor.util.hex
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable

/** The names of the authentication providers, as `authenticate("clerk") { ... }` gives them. */
object AuthProviders {
    /** A Clerk session token in `Authorization: Bearer`. */
    const val CLERK = "clerk"

    /** The cookie of the phone number sign-in (or what a test puts in its place, see `AppOverrides.sessionAuthentication`). */
    const val SESSION = "session"
}

/** What the cookie of the phone number sign-in holds: the claims of whoever signed in (`Phone`). */
@Serializable
data class BookASpaceSession(val claims: List<List<String>>, val issuedAt: Long) {
    fun principal(): Principal = Principal("Cookies", claims.map { it[0] to it[1] })
}

/**
 * Authentication, as Ktor does it:
 *
 * - `jwt("clerk")`: a Clerk session token, which is RS256 only, signed with a key in Clerk's JWKS (found by its `kid`, kept for a while and fetched again at most
 *   so often), issued by `Clerk:Issuer`, not expired (30 seconds of leeway), with a `sub`, and issued to one of `Clerk:AuthorizedParties` (`azp`). Only there when Clerk is
 *   turned on. The principal is a [Principal] with the token's claims.
 * - `session`: the cookie of the phone number sign-in, a Ktor session whose cookie is encrypted and signed with the key in `DataProtection:KeysPath`
 *   ([CookieKey]). A test can put its own provider in its place.
 *
 * A request that is not signed in is a 401, and a route that is only for admins is a 403 (see `adminOnly`).
 */
fun Application.installAuthentication(core: CoreServices) {
    val options = core.clerkOptions
    val secure = core.config.isProduction
    val domain = if (secure) ".bookaspace.app" else null
    val keyBytes = core.cookieKey.bytes
    val encryptKey = keyBytes
    val signKey = MessageDigest.getInstance("SHA-256").digest(keyBytes + "sign".toByteArray())

    install(Sessions) {
        cookie<BookASpaceSession>(SESSION_COOKIE) {
            cookie.path = "/"
            cookie.maxAgeInSeconds = SESSION_LIFETIME
            cookie.httpOnly = true
            cookie.secure = secure
            cookie.domain = domain
            cookie.extensions["SameSite"] = "lax"
            transform(SessionTransportTransformerEncrypt(encryptKey, signKey))
        }
    }

    install(Authentication) {
        if (options.enabled) clerk(core)
        core.overrides.sessionAuthentication?.invoke(this) ?: session<BookASpaceSession>(AuthProviders.SESSION) {
            validate { session ->
                val now = core.clock.epochSecond()
                val age = now - session.issuedAt
                // Sliding: a cookie that has been used for more than half of its day is given a new day
                if (age in SESSION_LIFETIME / 2 until SESSION_LIFETIME) sessions.set(session.copy(issuedAt = now))
                session.takeIf { age < SESSION_LIFETIME }?.principal()
            }
            challenge { call.respond(HttpStatusCode.Unauthorized) }
        }
    }
}

private fun java.time.Clock.epochSecond(): Long = instant().epochSecond

const val SESSION_COOKIE = "bookaspace_session"

private const val SESSION_LIFETIME = 24 * 3600L

private fun AuthenticationConfig.clerk(core: CoreServices) {
    val options = core.clerkOptions
    val issuer = options.issuer!!.trimEnd('/')
    val jwks = JwkProviderBuilder(URI(options.jwksUrl ?: "$issuer/.well-known/jwks.json").toURL()).cached(10, 24, TimeUnit.HOURS).rateLimited(10, 1, TimeUnit.MINUTES).build()
    jwt(AuthProviders.CLERK) {
        verifier(jwks, issuer) {
            acceptLeeway(30)
            withClaimPresence("exp")
            withClaimPresence("sub")
        }
        validate { credential ->
            val payload = credential.payload
            when {
                payload.getClaim("azp").asString()?.let { it in options.authorizedParties } != true -> refuse("azp")
                payload.subject.isNullOrEmpty() -> refuse("subject")
                else -> Principal(ClerkAuthentication.SCHEME, claimsOf(payload))
            }
        }
        challenge { _, _ ->
            // A request with no token at all is not a token that was refused
            val sent = call.request.headers[HttpHeaders.Authorization] != null
            if (sent) core.metrics.authFailures.add(1, tags("reason" to (call.attributes.getOrNull(RefusedBecause) ?: reasonOf(jwks, issuer, call.request.headers[HttpHeaders.Authorization]!!))))
            call.response.header(HttpHeaders.WWWAuthenticate, if (sent) "Bearer error=\"invalid_token\"" else "Bearer")
            call.respond(HttpStatusCode.Unauthorized)
        }
    }
}

private val RefusedBecause = AttributeKey<String>("bookaspace.auth.refused")

private fun ApplicationCall.refuse(reason: String): Principal? {
    attributes.put(RefusedBecause, reason)
    return null
}

/**
 * What is counted for a token that was refused: a few words that are ours (`expired`, `signature`, `unknown_key`, `issuer`, `invalid`). Ktor's `jwt` says only that the
 * token is not valid, so the token is looked at again, which is only done for the ones that were refused.
 */
private fun reasonOf(jwks: JwkProvider, issuer: String, header: String): String =
    try {
        val jwt = JWT.decode(header.substringAfter(' ').trim())
        val key = try { jwks.get(jwt.keyId).publicKey as RSAPublicKey } catch (_: JwkException) { return "unknown_key" }
        JWT.require(Algorithm.RSA256(key, null)).withIssuer(issuer).acceptLeeway(30).build().verify(jwt)
        "invalid"
    } catch (_: TokenExpiredException) {
        "expired"
    } catch (_: SignatureVerificationException) {
        "signature"
    } catch (_: AlgorithmMismatchException) {
        "signature"
    } catch (_: InvalidClaimException) {
        "issuer"
    } catch (_: JWTVerificationException) {
        "invalid"
    }

/** The claims of the token that are text, by their name: `sub`, `email`, `name`, `azp`, and the rest. */
private fun claimsOf(payload: Payload): List<Pair<String, String>> =
    payload.claims.mapNotNull { (name, claim) -> (claim.asString() ?: claim.asLong()?.toString())?.let { name to it } }
