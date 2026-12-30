package app.bookaspace.auth

import com.auth0.jwk.JwkProvider
import com.auth0.jwk.NetworkException
import com.auth0.jwk.JwkException
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.interfaces.DecodedJWT
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import java.security.interfaces.RSAPublicKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Checks the OAuth access tokens that Clerk gives to other programs, such as an AI assistant, to act for somebody who agreed to it.
 *
 * They are signed with the same keys and have the same issuer as the session tokens of the web app, so each kind has to be refused where the other is
 * expected. An access token says what it is (`typ` is `at+jwt`) and what it is for (`aud`): here it has to be for [audience], and the rest of the API takes
 * none of them (see `installAuthentication`).
 */
class ClerkAccessTokens(private val keys: JwkProvider, private val issuer: String, private val audience: String) {
    /** Who the token is for, or null if it is not one to accept. Clerk not answering is thrown, as that says nothing about the token. */
    suspend fun verify(token: String): Principal? {
        val payload =
            try {
                val sent = JWT.decode(token)
                if (!sent.isAccessToken || sent.keyId == null) return null
                val key = withContext(Dispatchers.IO) { keys.get(sent.keyId) }.publicKey as? RSAPublicKey ?: return null
                JWT.require(Algorithm.RSA256(key, null))
                    .withIssuer(issuer)
                    .withAudience(audience)
                    .withClaimPresence("exp")
                    .withClaimPresence("sub")
                    .acceptLeeway(30)
                    .build()
                    .verify(sent)
            } catch (_: JWTVerificationException) {
                return null
            } catch (e: JwkException) {
                if (e is NetworkException) throw e
                return null // no such key
            }

        return if (payload.subject.isNullOrEmpty()) null else Principal(Principal.CLERK, claimsOf(payload))
    }
}

/** Whether it is an OAuth access token (RFC 9068), and not a session token. */
internal val DecodedJWT.isAccessToken: Boolean get() = type?.lowercase()?.removePrefix("application/") == "at+jwt"

/** What is sent in `Authorization: Bearer`, or null if nothing is. */
internal fun ApplicationCall.bearerToken(): String? {
    val header = request.headers[HttpHeaders.Authorization] ?: return null
    return if (header.startsWith("Bearer ", ignoreCase = true)) header.substring("Bearer ".length).trim().ifEmpty { null } else null
}
