package app.bookaspace.fbs.auth.clerk

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.options.OptionsValidationException
import java.net.URI

/**
 * The `Clerk` section of the configuration.
 *
 * @property issuer Clerk's Frontend API, such as `https://example.clerk.accounts.dev`, which is the `iss` of session tokens and where their keys
 * are. Signing in with Clerk is off without it.
 * @property authorizedParties The origins of the apps that may use a session token, checked against its `azp`, so a token issued to some other app
 * on the same Clerk instance is not accepted here.
 * @property jwksUrl Where the keys are, if not `{issuer}/.well-known/jwks.json`.
 * @property jwksJson The keys themselves, for when they can't be fetched, as in tests. Used instead of [jwksUrl].
 * @property webhookSecret The signing secret of the webhook endpoint in Clerk, `whsec_` and then base64, which is what shows that a webhook came from
 * Clerk. Webhooks are not accepted without it.
 */
class ClerkOptions(
    val issuer: String? = null,
    val authorizedParties: List<String> = emptyList(),
    val jwksUrl: String? = null,
    val jwksJson: String? = null,
    val webhookSecret: String? = null,
) {
    val enabled: Boolean get() = !issuer.isNullOrBlank()

    companion object {
        /** Whether signing in with Clerk is turned on: there is an issuer. */
        fun isEnabled(config: Configuration): Boolean = from(config).enabled

        fun from(config: Configuration): ClerkOptions {
            val section = config.section("Clerk")
            return ClerkOptions(section["Issuer"], section.getArray("AuthorizedParties"), section["JwksUrl"], section["JwksJson"], section["WebhookSecret"])
        }

        /** [from], and checked, for the application's start. */
        fun validated(config: Configuration): ClerkOptions {
            val options = from(config)
            if (options.enabled && options.authorizedParties.isEmpty()) {
                throw OptionsValidationException("Clerk:AuthorizedParties is required: the origins of the apps that may use a session token.")
            }

            if (options.enabled) {
                val uri = runCatching { URI(options.issuer!!) }.getOrNull()
                if (uri == null || !uri.isAbsolute || uri.scheme != "https") {
                    throw OptionsValidationException("Clerk:Issuer has to be the https address of Clerk's Frontend API.")
                }
            }

            return options
        }
    }
}
