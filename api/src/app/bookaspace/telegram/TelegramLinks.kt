package app.bookaspace.telegram

import app.bookaspace.accounts.Accounts
import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The Telegram chat an account is linked to. The `telegram_links` table. */
object TelegramLinks : Table("telegram_links") {
    val accountId = reference("account_id", Accounts, onDelete = ReferenceOption.CASCADE)
    val chatId = varchar("chat_id", 32).uniqueIndex("ux_telegram_links_chat_id")
    val linkedAt = timestamp("linked_at")

    override val primaryKey = PrimaryKey(accountId)
}

/** A code that, sent to the bot, links the chat to an account; one pending for each account. The `telegram_link_tokens` table. */
object TelegramLinkTokens : Table("telegram_link_tokens") {
    val accountId = reference("account_id", Accounts, onDelete = ReferenceOption.CASCADE)
    val tokenHash = varchar("token_hash", 64).uniqueIndex("ux_telegram_link_tokens_token_hash")
    val expiresAt = timestamp("expires_at")

    override val primaryKey = PrimaryKey(accountId)
}

data class TelegramLink(val accountId: UUID, val chatId: String, val linkedAt: Instant = Instant.now())

data class TelegramLinkToken(val accountId: UUID, val tokenHash: String, val expiresAt: Instant)

class TelegramLinkRepository(private val db: Database) {
    suspend fun findByAccount(accountId: UUID): TelegramLink? =
        db.transaction { TelegramLinks.selectAll().where { TelegramLinks.accountId eq accountId }.firstOrNull()?.toLink() }

    /** The chat each of the accounts is linked to. Accounts with none are left out. */
    suspend fun chatsOf(accountIds: Collection<UUID>): Map<UUID, String> =
        if (accountIds.isEmpty()) {
            emptyMap()
        } else {
            db.transaction { TelegramLinks.selectAll().where { TelegramLinks.accountId inList accountIds }.associate { it[TelegramLinks.accountId].value to it[TelegramLinks.chatId] } }
        }

    suspend fun findByChat(chatId: String): TelegramLink? = db.transaction { TelegramLinks.selectAll().where { TelegramLinks.chatId eq chatId }.firstOrNull()?.toLink() }

    /** Links the chat to the account, replacing the one it had. A chat that is linked to another account is refused with a duplicate-key error. */
    suspend fun save(link: TelegramLink) {
        db.transaction {
            TelegramLinks.saveWhere({ TelegramLinks.accountId eq link.accountId }) { it.write(link) }
        }
    }

    suspend fun findByAccounts(accountIds: Collection<UUID>): List<TelegramLink> =
        db.transaction { if (accountIds.isEmpty()) emptyList() else TelegramLinks.selectAll().where { TelegramLinks.accountId inList accountIds }.map { it.toLink() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertAll(links: List<TelegramLink>) {
        db.transaction { TelegramLinks.insertAll(links) { write(it) } }
    }

    suspend fun unlink(accountId: UUID) {
        db.transaction { TelegramLinks.deleteWhere { TelegramLinks.accountId eq accountId } }
    }

    /** Takes the chat from whichever account other than [keeping] has it, as a chat is one account's. */
    suspend fun unlinkChat(chatId: String, keeping: UUID) {
        db.transaction { TelegramLinks.deleteWhere { (TelegramLinks.chatId eq chatId) and (TelegramLinks.accountId neq keeping) } }
    }

    /** The pending code, held until the transaction ends: the one who uses it first gets it, and a plain read would see how it was when the transaction began. */
    suspend fun lockToken(tokenHash: String): TelegramLinkToken? =
        db.transaction { TelegramLinkTokens.selectAll().where { TelegramLinkTokens.tokenHash eq tokenHash }.forUpdate().firstOrNull()?.toToken() }

    /** The code the account has pending, if it has one. */
    suspend fun tokenOf(accountId: UUID): TelegramLinkToken? =
        db.transaction { TelegramLinkTokens.selectAll().where { TelegramLinkTokens.accountId eq accountId }.firstOrNull()?.toToken() }

    suspend fun findTokenByAccount(accountId: UUID): TelegramLinkToken? =
        db.transaction { TelegramLinkTokens.selectAll().where { TelegramLinkTokens.accountId eq accountId }.firstOrNull()?.toToken() }

    /** Makes this the account's pending code, replacing the last. */
    suspend fun saveToken(token: TelegramLinkToken) {
        db.transaction {
            TelegramLinkTokens.saveWhere({ TelegramLinkTokens.accountId eq token.accountId }) { it.write(token) }
        }
    }

    suspend fun findTokensByAccounts(accountIds: Collection<UUID>): List<TelegramLinkToken> =
        db.transaction { if (accountIds.isEmpty()) emptyList() else TelegramLinkTokens.selectAll().where { TelegramLinkTokens.accountId inList accountIds }.map { it.toToken() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertTokens(tokens: List<TelegramLinkToken>) {
        db.transaction { TelegramLinkTokens.insertAll(tokens) { write(it) } }
    }

    suspend fun deleteToken(accountId: UUID) {
        db.transaction { TelegramLinkTokens.deleteWhere { TelegramLinkTokens.accountId eq accountId } }
    }

    private fun UpdateBuilder<*>.write(link: TelegramLink) {
        this[TelegramLinks.accountId] = link.accountId
        this[TelegramLinks.chatId] = link.chatId
        this[TelegramLinks.linkedAt] = link.linkedAt
    }

    private fun UpdateBuilder<*>.write(token: TelegramLinkToken) {
        this[TelegramLinkTokens.accountId] = token.accountId
        this[TelegramLinkTokens.tokenHash] = token.tokenHash
        this[TelegramLinkTokens.expiresAt] = token.expiresAt
    }

    private fun ResultRow.toLink() = TelegramLink(this[TelegramLinks.accountId].value, this[TelegramLinks.chatId], this[TelegramLinks.linkedAt])

    private fun ResultRow.toToken() = TelegramLinkToken(this[TelegramLinkTokens.accountId].value, this[TelegramLinkTokens.tokenHash], this[TelegramLinkTokens.expiresAt])
}
