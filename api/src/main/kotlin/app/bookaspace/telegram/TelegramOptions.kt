package app.bookaspace.telegram

import kotlinx.serialization.Serializable

/**
 * The `telegram` section of the settings.
 *
 * @property webhookSecret Sent to Telegram when registering the webhook and echoed back on every update in the
 * `X-Telegram-Bot-Api-Secret-Token` header, so the bot endpoint can tell Telegram apart from anyone else who can reach it. Telegram only accepts
 * A-Z, a-z, 0-9, `_` and `-` in it, and 16 characters at least keep it from being guessed.
 * @property botUsername The bot's username, without the @, that the link for connecting Telegram to an account opens. Asked of Telegram
 * when it is first needed if left out.
 * @property messagesPerSecond What the bot sends in a second, all together: Telegram allows about 30.
 */
@Serializable
class TelegramOptions(
    val token: String,
    val webhookUrl: String,
    val webhookSecret: String,
    val botUsername: String? = null,
    val messagesPerSecond: Int = 25,
) {
    init {
        require(token.isNotBlank() && webhookUrl.isNotBlank()) { "TELEGRAM_TOKEN and TELEGRAM_WEBHOOK_URL are required." }
        require(WEBHOOK_SECRET.matches(webhookSecret)) { "TELEGRAM_WEBHOOK_SECRET has to be 16 to 256 characters of A-Z, a-z, 0-9, '_' or '-'." }
        require(messagesPerSecond >= 1) { "TELEGRAM_MESSAGES_PER_SECOND has to be 1 or more." }
    }
}

private val WEBHOOK_SECRET = Regex("^[A-Za-z0-9_-]{16,256}$")
