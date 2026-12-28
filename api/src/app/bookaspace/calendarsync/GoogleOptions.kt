package app.bookaspace.calendarsync

import kotlinx.serialization.Serializable

/**
 * The `google` section of the settings.
 *
 * @property serviceAccountJsonBase64 The service account's JSON key in base64, which bookings are copied to organisations' calendars as.
 * A calendar is shared with its email to be connected.
 */
@Serializable
class GoogleOptions(val serviceAccountJsonBase64: String) {
    init {
        require(serviceAccountJsonBase64.isNotBlank()) { "GOOGLE_SERVICE_ACCOUNT_JSON_BASE64 is required." }
    }
}
