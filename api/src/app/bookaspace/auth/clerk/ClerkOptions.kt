package app.bookaspace.auth.clerk

import java.net.URI
import kotlinx.serialization.Serializable

/**
 * The `clerk` section of the settings.
 *
 * @property issuer Clerk's Frontend API, such as `https://example.clerk.accounts.dev`, which is the `iss` of session tokens and where their keys
 * are. Signing in with Clerk is off without it.
 * @property authorizedParties The origins of the apps that may use a session token, separated by commas, checked against its `azp`, so a token issued to
 * some other app on the same Clerk instance is not accepted here.
 * @property jwksUrl Where the keys are, if not `{issuer}/.well-known/jwks.json`.
 * @property webhookSecret The signing secret of the webhook endpoint in Clerk, `whsec_` and then base64, which is what shows that a webhook came from
 * Clerk. Webhooks are not accepted without it.
 */
@Serializable
class ClerkOptions(
    val issuer: String? = null,
    val authorizedParties: String = "",
    val jwksUrl: String? = null,
    val webhookSecret: String? = null,
) {
    val enabled: Boolean get() = !issuer.isNullOrBlank()

    /** [issuer] as tokens have it, without a slash at the end. Only with Clerk turned on. */
    val issuerUrl: String get() = issuer!!.trimEnd('/')

    val authorizedPartyList: List<String> get() = authorizedParties.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    init {
        if (enabled) {
            require(authorizedPartyList.isNotEmpty()) { "CLERK_AUTHORIZED_PARTIES is required: the origins of the apps that may use a session token." }
            require(URI(issuer!!).scheme == "https") { "CLERK_ISSUER has to be the https address of Clerk's Frontend API." }
        }
    }
}
