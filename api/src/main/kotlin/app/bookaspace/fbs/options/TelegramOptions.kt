package app.bookaspace.fbs.options

import app.bookaspace.fbs.config.Configuration

/**
 * The `Telegram` section of the configuration.
 *
 * @property webhookSecret Sent to Telegram when registering the webhook and echoed back on every update in the
 * `X-Telegram-Bot-Api-Secret-Token` header, so the bot endpoint can tell Telegram apart from anyone else who can reach it.
 * @property botUsername The bot's username, without the @, that the link for connecting Telegram to an account opens. Asked of Telegram
 * when it is first needed if left out.
 */
class TelegramOptions(
    val token: String,
    val webhookUrl: String,
    val webhookSecret: String,
    val botUsername: String? = null,
    /** Where the Bot API is (`Telegram:BaseUrl`, which the C# did not have: it is for pointing a run at something that is not Telegram). */
    val baseUrl: String = "https://api.telegram.org",
) {
    companion object {
        private val webhookSecretPattern = Regex("^[A-Za-z0-9_-]{16,256}$")

        /**
         * Telegram only accepts A-Z, a-z, 0-9, '_' and '-' in a secret token. At least 16 characters
         * keeps it from being guessable.
         */
        fun isValidWebhookSecret(secret: String?): Boolean = secret != null && webhookSecretPattern.matches(secret)

        /** Read from `Telegram`, and checked: what is missing stops the application from starting, as the C# options validation did. */
        fun from(config: Configuration): TelegramOptions {
            val section = config.section("Telegram")
            val token = section["Token"]
            val url = section["WebhookUrl"]
            val secret = section["WebhookSecret"]
            if (token.isNullOrBlank() || url.isNullOrBlank() || !isValidWebhookSecret(secret)) {
                throw OptionsValidationException(
                    "Telegram:Token, Telegram:WebhookUrl and Telegram:WebhookSecret are required. " +
                        "The secret must be 16-256 characters of A-Z, a-z, 0-9, '_' or '-'.",
                )
            }

            return TelegramOptions(token, url, secret!!, section["BotUsername"], section["BaseUrl"]?.takeIf { it.isNotBlank() } ?: "https://api.telegram.org")
        }
    }
}

/** What the C# `OptionsValidationException` was: the options are not what the application needs. */
class OptionsValidationException(message: String) : IllegalStateException(message)
