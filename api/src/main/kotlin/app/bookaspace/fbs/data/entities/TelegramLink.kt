package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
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

object TelegramLinks : Table<TelegramLink>("TelegramLink") {
    val id = uuid("Id", TelegramLink::id).primaryKey()
    val userId = uuid("UserId", TelegramLink::userId)
    val chatId = stringOrNull("ChatId", 32, TelegramLink::chatId)
    val linkedAt = instantOrNull("LinkedAt", get = TelegramLink::linkedAt)
    val tokenHash = stringOrNull("TokenHash", 64, TelegramLink::tokenHash)
    val tokenExpiresAt = instantOrNull("TokenExpiresAt", microseconds = true, get = TelegramLink::tokenExpiresAt)

    init {
        uniqueIndex("UX_TelegramLink_UserId", userId)
        uniqueIndex("UX_TelegramLink_ChatId", chatId)
        uniqueIndex("UX_TelegramLink_TokenHash", tokenHash)
    }

    override fun read(row: Row) =
        TelegramLink(
            id = row[id],
            userId = row[userId],
            chatId = row[chatId],
            linkedAt = row[linkedAt],
            tokenHash = row[tokenHash],
            tokenExpiresAt = row[tokenExpiresAt],
        )
}
