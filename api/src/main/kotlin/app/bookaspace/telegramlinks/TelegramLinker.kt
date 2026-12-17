package app.bookaspace.telegramlinks

import app.bookaspace.data.Repositories
import app.bookaspace.data.isDuplicate
import app.bookaspace.telegram.TelegramAccountLinks
import app.bookaspace.telegram.TelegramBotIdentity
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.telegram.TelegramLinkToken
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.tenancy.InviteTokens
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Links a person's account to a Telegram chat, with a link that can be used once, and for a few minutes. */
class TelegramLinker(
    private val repos: Repositories,
    private val identity: TelegramBotIdentity,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock = Clock.systemUTC(),
) : TelegramAccountLinks {
    private val links = repos.telegram

    class Started(val url: String, val expiresAt: Instant)

    class Status(val linked: Boolean, val linkedAt: Instant?)

    /** A link to open in Telegram. It replaces one that hasn't been used, and doesn't touch the chat that is linked already until it is. */
    suspend fun start(accountId: UUID): Started {
        val token = InviteTokens.generate()
        val pending = TelegramLinkToken(accountId, InviteTokens.hash(token), clock.instant() + TOKEN_LIFETIME)

        try {
            links.saveToken(pending)
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            // Asked twice at the same moment, and the other made the row
            links.saveToken(pending)
        }

        return Started("https://t.me/${identity.username()}?start=$token", pending.expiresAt)
    }

    suspend fun get(accountId: UUID): Status {
        val link = links.findByAccount(accountId)
        return Status(link != null, link?.linkedAt)
    }

    suspend fun unlink(accountId: UUID) {
        repos.db.transaction {
            links.unlink(accountId)
            links.deleteToken(accountId)
        }
    }

    /**
     * Links the chat to whoever asked for the token, if it is one that is waiting and hasn't run out, and the token
     * can't be used again. A chat is one person's: if it was linked to another account, that one is unlinked.
     *
     * @return The name of the account, or null if the token was no good.
     */
    suspend fun complete(token: String, chatId: String): String? {
        val now = clock.instant()

        val accountId =
            try {
                repos.db.transaction {
                    val pending = links.lockToken(InviteTokens.hash(token))?.takeIf { it.expiresAt > now } ?: return@transaction null
                    links.deleteToken(pending.accountId)
                    links.unlinkChat(chatId, keeping = pending.accountId)
                    links.save(TelegramLink(pending.accountId, chatId, now))
                    pending.accountId
                }
            } catch (e: Exception) {
                if (!e.isDuplicate()) throw e
                // Another account was being linked to this chat at the same moment: try again
                return null
            } ?: return null

        metrics.telegramLinked.add(1)

        val account = repos.accounts.find(accountId)
        return account?.name ?: account?.email ?: "your account"
    }

    /**
     * Connects the chat to the account for notifications, unless the account already has a chat connected or another
     * account has this chat. Used after a claim, where the chat has just proved who the user is.
     */
    override suspend fun linkIfNone(accountId: UUID, chatId: String) {
        if (links.findByChat(chatId) != null || links.findByAccount(accountId) != null) return

        try {
            links.save(TelegramLink(accountId, chatId, clock.instant()))
            metrics.telegramLinked.add(1)
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            // Another account connected this chat at the same moment, and keeps it
        }
    }

    companion object {
        val TOKEN_LIFETIME: Duration = Duration.ofMinutes(10)
    }
}
