package app.bookaspace.fbs.telegramlinks

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.TelegramLink
import app.bookaspace.fbs.data.legacy.TelegramLinks
import app.bookaspace.fbs.data.legacy.UserAccounts
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.telegram.TelegramAccountLinks
import app.bookaspace.fbs.telegram.TelegramBotIdentity
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.tenancy.InviteTokens
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Links a person's account to a Telegram chat, with a link that can be used once, and for a few minutes. */
class TelegramLinker(
    private val db: Database,
    private val identity: TelegramBotIdentity,
    private val metrics: FbsMetrics,
    private val clock: Clock = Clock.systemUTC(),
) : TelegramAccountLinks {
    class Started(val token: String, val url: String, val expiresAt: Instant)

    class Status(val linked: Boolean, val linkedAt: Instant?)

    /** A link to open in Telegram. It replaces one that hasn't been used, and doesn't touch the chat that is linked already until it is. */
    suspend fun start(userId: UUID): Started {
        val token = InviteTokens.generate()
        val hash = InviteTokens.hash(token)
        val expiresAt = clock.instant() + TOKEN_LIFETIME

        val updated = setToken(userId, hash, expiresAt)
        if (updated == 0) {
            try {
                db.insert(TelegramLinks, TelegramLink(id = UUID.randomUUID(), userId = userId, tokenHash = hash, tokenExpiresAt = expiresAt))
            } catch (e: Exception) {
                if (!e.isDuplicate()) throw e
                // Asked twice at the same moment, and the other made the row
                setToken(userId, hash, expiresAt)
            }
        }

        val username = identity.username()
        return Started(token, "https://t.me/$username?start=$token", expiresAt)
    }

    suspend fun get(userId: UUID): Status {
        val link = db.selectOne(TelegramLinks, "WHERE UserId = ?", userId)
        return Status(link?.chatId != null, link?.linkedAt)
    }

    suspend fun unlink(userId: UUID) {
        db.execute("UPDATE TelegramLink SET ChatId = NULL, LinkedAt = NULL, TokenHash = NULL, TokenExpiresAt = NULL WHERE UserId = ?", userId)
    }

    /**
     * Links the chat to whoever asked for the token, if it is one that is waiting and hasn't run out, and the token
     * can't be used again. A chat is one person's: if it was linked to another account, that one is unlinked.
     *
     * @return The name of the account, or null if the token was no good.
     */
    suspend fun complete(token: String, chatId: String): String? {
        val hash = InviteTokens.hash(token)
        val now = clock.instant()

        val userId: UUID =
            try {
                db.legacyTransaction {
                    // Read for update: the token is used by whoever gets here first, and a plain read would see how it was when this began
                    val link = db.selectOne(TelegramLinks, "WHERE TokenHash = ? AND TokenExpiresAt > ? FOR UPDATE", hash, now) ?: return@legacyTransaction null
                    db.execute("UPDATE TelegramLink SET ChatId = NULL, LinkedAt = NULL WHERE ChatId = ? AND UserId <> ?", chatId, link.userId)
                    db.execute(
                        "UPDATE TelegramLink SET ChatId = ?, LinkedAt = ?, TokenHash = NULL, TokenExpiresAt = NULL WHERE Id = ?",
                        chatId,
                        now,
                        link.id,
                    )
                    link.userId
                }
            } catch (e: Exception) {
                if (!e.isDuplicate()) throw e
                // Another chat was being linked to this chat at the same moment: try again
                return null
            } ?: return null

        metrics.telegramLinked.add(1)

        val account = db.selectOne(UserAccounts, "WHERE Id = ?", userId)
        return account?.name ?: account?.email ?: "your account"
    }

    /**
     * Connects the chat to the account for notifications, unless the account already has a chat connected or another
     * account has this chat. Used after a claim, where the chat has just proved who the user is.
     */
    override suspend fun linkIfNone(userId: UUID, chatId: String) {
        try {
            val taken = db.exists("SELECT 1 FROM TelegramLink WHERE ChatId = ? LIMIT 1", chatId)
            val link = db.selectOne(TelegramLinks, "WHERE UserId = ?", userId)
            if (taken || link?.chatId != null) {
                return
            }

            val now = clock.instant()
            if (link == null) {
                db.insert(TelegramLinks, TelegramLink(id = UUID.randomUUID(), userId = userId, chatId = chatId, linkedAt = now))
                metrics.telegramLinked.add(1)
            } else if (db.execute("UPDATE TelegramLink SET ChatId = ?, LinkedAt = ? WHERE Id = ? AND ChatId IS NULL", chatId, now, link.id) > 0) {
                metrics.telegramLinked.add(1)
            }
        } catch (e: Exception) {
            if (!e.isDuplicate()) throw e
            // Another account connected this chat at the same moment, and keeps it
        }
    }

    private suspend fun setToken(userId: UUID, hash: String, expiresAt: Instant): Int =
        db.execute("UPDATE TelegramLink SET TokenHash = ?, TokenExpiresAt = ? WHERE UserId = ?", hash, expiresAt, userId)

    companion object {
        val TOKEN_LIFETIME: Duration = Duration.ofMinutes(10)
    }
}
