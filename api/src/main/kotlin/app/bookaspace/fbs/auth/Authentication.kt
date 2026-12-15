package app.bookaspace.fbs.auth

import io.ktor.server.application.ApplicationCall

/**
 * Who is making a request, as the scheme that knew them found it: claims by type, as ASP.NET's `ClaimsPrincipal` held them. The cookie has `Phone`;
 * a Clerk session token has `sub`, `name`, `email`, `azp` and the rest of what Clerk puts in it.
 */
class Principal(val scheme: String, val claims: List<Pair<String, String>>) {
    /** The first claim of [type], or null. (`User.FindFirstValue` / `User.ClaimValue`) */
    fun claim(type: String): String? = claims.firstOrNull { it.first == type }?.second

    fun hasClaim(type: String): Boolean = claims.any { it.first == type }

    override fun toString(): String = "Principal($scheme, ${claims.map { it.first }})"
}

/** What a scheme made of a request. */
sealed interface AuthResult {
    /** Somebody. */
    class Success(val principal: Principal, val renewal: (suspend (ApplicationCall) -> Unit)? = null) : AuthResult

    /** Nothing was sent that the scheme looks at (no cookie, no token). */
    data object NoResult : AuthResult

    /**
     * Something was sent and it is not good. [challenge] is the `WWW-Authenticate` value the scheme answers with (Clerk), if it has one;
     * [reason] is what is counted, in a few words that are ours.
     */
    class Failure(val reason: String, val challenge: String? = null) : AuthResult
}

/**
 * A way of finding out who is making a request, as an ASP.NET authentication scheme is: it authenticates, and it knows how to refuse
 * somebody it can't (challenge: 401) or won't (forbid: 403).
 */
interface AuthScheme {
    val name: String

    suspend fun authenticate(call: ApplicationCall): AuthResult

    /** Refuses, for a request that is not signed in. Sends the response. */
    suspend fun challenge(call: ApplicationCall, failure: AuthResult.Failure?)

    /** Refuses, for somebody who is signed in but may not. Sends the response. */
    suspend fun forbid(call: ApplicationCall)
}
