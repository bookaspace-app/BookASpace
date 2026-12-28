package app.bookaspace.testing

import app.bookaspace.auth.AuthProviders
import app.bookaspace.auth.Principal
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.response.respond

/** The header that carries the phone number a test signs in as. */
const val PHONE_HEADER = "X-Test-Phone"

private const val TEST_SCHEME = "Test"

/**
 * The same sign-in for the routes that are written with Ktor: the provider named `session` (what `authenticate("session")` asks for), which signs a request in as the
 * phone number of `X-Test-Phone` and refuses one without it with a plain 401. Put in `AppOverrides.sessionAuthentication`.
 */
fun AuthenticationConfig.testPhoneSession() {
    register(
        object : AuthenticationProvider(object : Config(AuthProviders.SESSION) {}) {
            override suspend fun onAuthenticate(context: AuthenticationContext) {
                val phone = context.call.request.headers[PHONE_HEADER]
                if (phone != null) {
                    context.principal(Principal(TEST_SCHEME, listOf("Phone" to phone)))
                } else {
                    context.challenge(TEST_SCHEME, AuthenticationFailedCause.NoCredentials) { challenge, call ->
                        call.respond(HttpStatusCode.Unauthorized)
                        challenge.complete()
                    }
                }
            }
        },
    )
}
