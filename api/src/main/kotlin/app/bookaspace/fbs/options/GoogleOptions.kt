package app.bookaspace.fbs.options

import app.bookaspace.fbs.config.Configuration

/**
 * The `Google` section of the configuration.
 *
 * @property serviceAccountJsonCredential The service account, as its JSON key in base64, that bookings are copied to organisations' calendars as.
 * A calendar is shared with its email to be connected.
 */
class GoogleOptions(val serviceAccountJsonCredential: String) {
    companion object {
        fun from(config: Configuration): GoogleOptions {
            val credential = config["Google:ServiceAccountJsonCredential"]
            if (credential.isNullOrBlank()) throw OptionsValidationException("A validation error has occurred.")
            return GoogleOptions(credential)
        }
    }
}
