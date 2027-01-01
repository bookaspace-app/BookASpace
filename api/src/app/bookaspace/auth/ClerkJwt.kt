package app.bookaspace.auth

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.clerk.ClerkOptions
import app.bookaspace.telemetry.measure
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwk.JwksHttpResponse
import com.auth0.jwt.JWT
import com.auth0.jwt.interfaces.Payload
import com.auth0.jwt.interfaces.Verification
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.util.AttributeKey
import app.bookaspace.telemetry.tags
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.session
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.sessions.cookie
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.Tracer
import java.net.HttpURLConnection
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
    fun principal(): Principal = Principal(Principal.COOKIES, claims.map { it[0] to it[1] })
}

/**
 * Authentication, as Ktor does it:
 *
 * - `jwt("clerk")`: a Clerk session token, which is RS256 only, signed with a key in Clerk's JWKS (found by its `kid`, kept for a while and fetched again at most
 *   so often), issued by `CLERK_ISSUER`, not expired (30 seconds of leeway), with a `sub`, and issued to one of `CLERK_AUTHORIZED_PARTIES` (`azp`). An OAuth access token is
 *   refused: those are for `/mcp` only (see [ClerkAccessTokens]). Only there when Clerk is turned on. The principal is a [Principal] with the token's claims.
 * - `session`: the cookie of the phone number sign-in, a Ktor session whose cookie is encrypted and signed with the key in `COOKIE_KEYS_PATH`
 *   ([CookieKey]). A test can put its own provider in its place.
 *
 * A request that is not signed in is a 401, and a route that is only for admins is a 403 (see `adminOnly`).
 */
fun Application.installAuthentication(core: CoreServices) {
    val options = core.settings.clerk
    val cookieSettings = core.settings.cookie
    val encryptKey = core.cookieKey.bytes
    val signKey = MessageDigest.getInstance("SHA-256").digest(encryptKey + "sign".toByteArray())

    install(Sessions) {
        cookie<BookASpaceSession>(SESSION_COOKIE) {
            cookie.path = "/"
            cookie.maxAgeInSeconds = SESSION_LIFETIME
            cookie.httpOnly = true
            cookie.secure = cookieSettings.secure
            cookie.domain = cookieSettings.domain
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
    val options = core.settings.clerk
    jwt(AuthProviders.CLERK) {
        verifier(core.clerkKeys, options.issuerUrl) {
            clerkTokenRules()
        }
        validate { credential ->
            val payload = credential.payload
            when {
                payload.getClaim("azp").asString()?.let { it in options.authorizedPartyList } != true -> refuse("azp")
                payload.subject.isNullOrEmpty() -> refuse("subject")
                // What somebody let an AI assistant do is not everything they can do themselves
                bearerToken()?.let { JWT.decode(it).isAccessToken } != false -> refuse("access_token")
                else -> Principal(Principal.CLERK, claimsOf(payload))
            }
        }
        challenge { _, _ ->
            // A request with no token at all is not a token that was refused
            val sent = call.request.headers[HttpHeaders.Authorization] != null
            if (sent) core.metrics.authFailures.add(1, tags("reason" to (call.attributes.getOrNull(RefusedBecause) ?: "invalid")))
            call.response.header(HttpHeaders.WWWAuthenticate, if (sent) "Bearer error=\"invalid_token\"" else "Bearer")
            call.respond(HttpStatusCode.Unauthorized)
        }
    }
}

/** Clerk's keys, which tokens are signed with: kept for a while, and fetched again at most so often. */
fun clerkKeys(options: ClerkOptions, tracer: Tracer? = null): JwkProvider {
    val url = URI(options.jwksUrl ?: "${options.issuerUrl}/.well-known/jwks.json").toURL()
    val builder = JwkProviderBuilder(url).cached(10, 24, TimeUnit.HOURS).rateLimited(10, 1, TimeUnit.MINUTES)
    // Auth0 uses URLConnection, outside the Ktor client. Trace only network fetches, below both caches.
    if (tracer != null && url.protocol in listOf("http", "https")) {
        builder.httpClient { endpoint ->
            val span = tracer.spanBuilder("GET").setSpanKind(SpanKind.CLIENT)
                .setAttribute("http.request.method", "GET")
                .setAttribute("server.address", endpoint.host)
                .setAttribute("url.full", "${endpoint.protocol}://${endpoint.host}")
                .startSpan()
            span.measure {
                val connection = endpoint.openConnection() as HttpURLConnection
                connection.setRequestProperty("Accept", "application/json")
                span.setAttribute("http.response.status_code", connection.responseCode.toLong())
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                JwksHttpResponse(body, connection.headerFields)
            }
        }
    }
    return builder.build()
}

/** What every token from Clerk has to be, whichever kind it is: for someone, and not expired (30 seconds of leeway). */
internal fun Verification.clerkTokenRules() {
    acceptLeeway(30)
    withClaimPresence("exp")
    withClaimPresence("sub")
}

private val RefusedBecause = AttributeKey<String>("bookaspace.auth.refused")

private fun ApplicationCall.refuse(reason: String): Principal? {
    attributes.put(RefusedBecause, reason)
    return null
}

/** The claims of the token that are text, by their name: `sub`, `email`, `name`, `azp`, and the rest. */
internal fun claimsOf(payload: Payload): List<Pair<String, String>> =
    payload.claims.mapNotNull { (name, claim) -> (claim.asString() ?: claim.asLong()?.toString())?.let { name to it } }
