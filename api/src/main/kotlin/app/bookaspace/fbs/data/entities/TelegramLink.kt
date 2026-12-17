package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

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

object TelegramLinks : Table("TelegramLink") {
    val id = uuidText("Id")
    val userId = uuidText("UserId")
    val chatId = varchar("ChatId", 32).nullable()
    val linkedAt = instant("LinkedAt").nullable()
    val tokenHash = varchar("TokenHash", 64).nullable()
    val tokenExpiresAt = instant("TokenExpiresAt", fractional = true).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_TelegramLink_UserId", userId)
        uniqueIndex("UX_TelegramLink_ChatId", chatId)
        uniqueIndex("UX_TelegramLink_TokenHash", tokenHash)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: TelegramLink) {
        this[TelegramLinks.id] = e.id
        this[TelegramLinks.userId] = e.userId
        this[TelegramLinks.chatId] = e.chatId
        this[TelegramLinks.linkedAt] = e.linkedAt
        this[TelegramLinks.tokenHash] = e.tokenHash
        this[TelegramLinks.tokenExpiresAt] = e.tokenExpiresAt
    }

    fun insert(e: TelegramLink) = insert { it.from(e) }
}

fun ResultRow.toTelegramLink() =
    TelegramLink(
        id = this[TelegramLinks.id],
        userId = this[TelegramLinks.userId],
        chatId = this[TelegramLinks.chatId],
        linkedAt = this[TelegramLinks.linkedAt],
        tokenHash = this[TelegramLinks.tokenHash],
        tokenExpiresAt = this[TelegramLinks.tokenExpiresAt],
    )
