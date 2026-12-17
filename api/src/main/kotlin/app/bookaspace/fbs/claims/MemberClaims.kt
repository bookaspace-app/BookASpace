package app.bookaspace.fbs.claims

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberClaimToken
import app.bookaspace.fbs.data.legacy.MemberClaimTokens
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.data.legacy.Tenants
import app.bookaspace.fbs.data.isDuplicate
import app.bookaspace.fbs.telegram.TelegramAccountLinks
import app.bookaspace.fbs.telegram.TelegramBotIdentity
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.tenancy.AuditLog
import app.bookaspace.fbs.tenancy.InviteTokens
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Claiming: attaching a Clerk account to a member imported from the old version (status
 * [MemberStatus.Unclaimed], no `TenantMember.userId`).
 *
 * The old version knew people by phone number and sent their login codes to a Telegram chat, which the import kept as
 * `TenantMember.legacyChatId`. To claim, a signed-in user asks for a one-time Telegram link
 * ([start]) and opens it. Telegram then sends `/start claim_<token>` to the bot from their chat,
 * and [complete] gives the account the member whose `legacyChatId` is that chat. Being able to send from
 * the chat is the proof of identity.
 *
 * The member keeps their phone, unit and notification settings, but always becomes a [MemberRole.Member], even
 * if they were an admin. The old bot let anyone link their chat to another person's phone number, so a
 * `legacyChatId` is not trusted with admin rights. Admins are made with [MemberPromotions].
 * See docs/runbooks/cutover-2-accounts.md.
 *
 * [links] is asked for when it is first needed, as it is another slice's (the Outbox slice's `TelegramLinker`).
 */
class MemberClaims(
    private val db: Database,
    private val identity: TelegramBotIdentity,
    private val metrics: FbsMetrics,
    private val clock: Clock,
    private val audit: AuditLog,
    links: () -> TelegramAccountLinks,
) : MemberClaimsContract {
    private val links: TelegramAccountLinks by lazy(links)

    override val startPrefix: String get() = START_PREFIX

    class Started(val url: String, val expiresAt: Instant)

    /**
     * The organisation with this slug, if the user can claim in it: it is active, has claiming on, and the user is not a member
     * of it already. Otherwise null.
     */
    suspend fun claimable(slug: String, userId: UUID): Tenant? {
        val tenant = db.selectOne(Tenants, "WHERE Slug = ? AND LegacyClaimEnabled = ? AND Status = ?", slug, true, TenantStatus.Active) ?: return null
        return if (db.exists("SELECT 1 FROM TenantMember WHERE TenantId = ? AND UserId = ?", tenant.id, userId)) null else tenant
    }

    /**
     * Makes the Telegram link to open, valid once for [TOKEN_LIFETIME]. Only a hash of the token is stored, and any
     * unused token the user had for this organisation is deleted.
     */
    suspend fun start(userId: UUID, tenant: Tenant): Started {
        val token = InviteTokens.generate()
        val expiresAt = clock.instant().plus(TOKEN_LIFETIME)

        db.execute("DELETE FROM MemberClaimToken WHERE UserId = ? AND TenantId = ? AND UsedAt IS NULL", userId, tenant.id)
        db.insert(
            MemberClaimTokens,
            MemberClaimToken(id = UUID.randomUUID(), userId = userId, tenantId = tenant.id, tokenHash = InviteTokens.hash(token), expiresAt = expiresAt),
        )

        val username = identity.username()
        return Started("https://t.me/$username?start=$START_PREFIX$token", expiresAt)
    }

    /**
     * Called by the bot when [chatId] sends `/start claim_<token>`. Attaches the account the token was made
     * for to the unclaimed member whose `legacyChatId` is [chatId], and uses up the token.
     */
    override suspend fun complete(token: String, chatId: String): ClaimResult {
        val result =
            try {
                db.legacyTransaction(retry = true) { completeOnce(token, chatId) }
            } catch (e: Exception) {
                if (!e.isDuplicate()) throw e
                // The unique index on (TenantId, UserId): the account is already a member of this organisation
                Completed(ClaimOutcome.AlreadyMember)
            }

        if (result.outcome == ClaimOutcome.Claimed) {
            metrics.placesClaimed.add(1)
            result.userId?.let { userId ->
                // Send their booking notifications to this chat, unless their account already has one connected
                links.linkIfNone(userId, chatId)
            }
        }

        return ClaimResult(result.outcome, result.memberName, result.organizationName)
    }

    private class Completed(val outcome: ClaimOutcome, val userId: UUID? = null, val memberName: String? = null, val organizationName: String? = null)

    private suspend fun completeOnce(token: String, chatId: String): Completed {
        val hash = InviteTokens.hash(token)
        val now = clock.instant()

        // Locked, so a token is used at most once even if it is opened twice at the same moment
        val claim = db.selectOne(MemberClaimTokens, "WHERE TokenHash = ? AND UsedAt IS NULL AND ExpiresAt > ? FOR UPDATE", hash, now)
            ?: return Completed(ClaimOutcome.NoSuchLink)

        val tenantId = claim.tenantId
        val tenant = db.selectOne(Tenants, "WHERE Id = ? AND LegacyClaimEnabled = ? AND Status = ?", tenantId, true, TenantStatus.Active)
            ?: return Completed(ClaimOutcome.Unavailable)

        // Locked, so that if several accounts open their links from this chat at the same moment, only one gets the member
        val places = db.select(TenantMembers, "WHERE TenantId = ? AND LegacyChatId = ? AND UserId IS NULL AND Status = ? FOR UPDATE", tenantId, chatId, MemberStatus.Unclaimed)
        if (places.size != 1) {
            // Leave the token unused, so they can still open it from the right chat
            return Completed(ClaimOutcome.NoMemberForChat, organizationName = tenant.name)
        }

        val place = places[0]
        val userId = claim.userId
        // Always Member, never Admin: see the remarks on the class
        db.execute("UPDATE TenantMember SET UserId = ?, Status = ?, Role = ? WHERE Id = ?", userId, MemberStatus.Active, MemberRole.Member, place.id)
        db.execute("UPDATE MemberClaimToken SET UsedAt = ? WHERE Id = ?", now, claim.id)
        audit.write(tenantId, place.id, "member.claimed", "Took over their place from the previous version.", "member", place.id)

        return Completed(ClaimOutcome.Claimed, userId, place.displayName, tenant.name)
    }

    companion object {
        const val START_PREFIX = "claim_"

        val TOKEN_LIFETIME: Duration = Duration.ofMinutes(10)
    }
}
