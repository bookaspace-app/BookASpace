package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID

/**
 * The Telegram chat a person gets their notifications in, across every organisation they are in. It is linked from
 * the app: the person asks for a link, and opening it in Telegram tells the bot which account it is for.
 *
 * There is a row per person from the first time they ask. [chatId] is set once the link is opened, and
 * [tokenHash] is only there while one is waiting to be, so it can be used once.
 */
data class TelegramLink(
    val id: UUID,
    val userId: UUID,
    val chatId: String? = null,
    val linkedAt: Instant? = null,
    /** SHA-256 of the token that is waiting to be used, in lower case hex. */
    val tokenHash: String? = null,
    val tokenExpiresAt: Instant? = null,
)
