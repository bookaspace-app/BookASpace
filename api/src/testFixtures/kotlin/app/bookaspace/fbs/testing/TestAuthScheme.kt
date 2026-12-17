package app.bookaspace.fbs.testing

import app.bookaspace.fbs.auth.AuthProviders
import app.bookaspace.fbs.auth.AuthResult
import app.bookaspace.fbs.auth.AuthScheme
import app.bookaspace.fbs.auth.Principal
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.response.respond

/** Signs requests in as the phone number in the `X-Test-Phone` header (the C# `TestAuthHandler`). A request without it is refused with a plain 401. */
class TestAuthScheme : AuthScheme {
    override val name: String get() = SCHEME

    override suspend fun authenticate(call: ApplicationCall): AuthResult {
        val phone = call.request.headers[PHONE_HEADER] ?: return AuthResult.NoResult
        return AuthResult.Success(Principal(SCHEME, listOf("Phone" to phone)))
    }

    override suspend fun challenge(call: ApplicationCall, failure: AuthResult.Failure?) = call.respond(HttpStatusCode.Unauthorized)

    override suspend fun forbid(call: ApplicationCall) = call.respond(HttpStatusCode.Forbidden)

    companion object {
        const val SCHEME = "Test"
        const val PHONE_HEADER = "X-Test-Phone"
    }
}

/**
 * The same sign-in for the routes that are written with Ktor: the provider named `session` (what `authenticate("session")` asks for), which signs a request in as the
 * phone number of `X-Test-Phone` and refuses one without it with a plain 401. Put in `AppOverrides.sessionAuthentication`.
 */
fun AuthenticationConfig.testPhoneSession() {
    register(
        object : AuthenticationProvider(object : Config(AuthProviders.SESSION) {}) {
            override suspend fun onAuthenticate(context: AuthenticationContext) {
                val phone = context.call.request.headers[TestAuthScheme.PHONE_HEADER]
                if (phone != null) {
                    context.principal(Principal(TestAuthScheme.SCHEME, listOf("Phone" to phone)))
                } else {
                    context.challenge(TestAuthScheme.SCHEME, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                        call.respond(HttpStatusCode.Unauthorized)
                        challenge.complete()
                    }
                }
            }
        },
    )
}
