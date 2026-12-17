package app.bookaspace.claims

import app.bookaspace.data.Database
import app.bookaspace.data.isDuplicate
import app.bookaspace.members.MemberClaimToken
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.MemberRepository
import app.bookaspace.telegram.TelegramAccountLinks
import app.bookaspace.telegram.TelegramBotIdentity
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.tenancy.AuditLog
import app.bookaspace.tenancy.InviteTokens
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenants.TenantRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class ClaimOutcome {
    Claimed,

    /** The token is unknown, already used, or expired. */
    NoSuchLink,

    /** The organisation doesn't exist, isn't active, or has claiming turned off. */
    Unavailable,

    /**
     * No unclaimed member has this chat as their `Member.legacyTelegramChatId`, or more than one does. The token
     * is not used up, so it can still be opened from the right chat.
     */
    NoMemberForChat,

    /** The account is already a member of the organisation. */
    AlreadyMember,
}

class ClaimResult(val outcome: ClaimOutcome, val memberName: String? = null, val organizationName: String? = null)

/**
 * Claiming: attaching a Clerk account to a member imported from the old version (status
 * [MemberStatus.Unclaimed], no account).
 *
 * The old version knew people by phone number and sent their login codes to a Telegram chat, which the import kept as
 * `Member.legacyTelegramChatId`. To claim, a signed-in user asks for a one-time Telegram link
 * ([start]) and opens it. Telegram then sends `/start claim_<token>` to the bot from their chat,
 * and [complete] gives the account the member whose `legacyTelegramChatId` is that chat. Being able to send from
 * the chat is the proof of identity.
 *
 * The member keeps their phone, team and notification settings, but always becomes a [MemberRole.Member], even
 * if they were an admin. The old bot let anyone link their chat to another person's phone number, so a
 * `legacyTelegramChatId` is not trusted with admin rights. Admins are made with [MemberPromotions].
 * See docs/runbooks/cutover-2-accounts.md.
 *
 * [links] is asked for when it is first needed, as it is another slice's (the Outbox slice's `TelegramLinker`).
 */
class MemberClaims(
    private val db: Database,
    private val identity: TelegramBotIdentity,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock,
    private val audit: AuditLog,
    links: () -> TelegramAccountLinks,
) {
    private val tenants = TenantRepository(db)
    private val members = MemberRepository(db)
    private val links: TelegramAccountLinks by lazy(links)

    val startPrefix: String get() = START_PREFIX

    class Started(val url: String, val expiresAt: Instant)

    /**
     * The organisation with this slug, if the account can claim in it: it is active, has claiming on, and the account is not a member
     * of it already. Otherwise null.
     */
    suspend fun claimable(slug: String, accountId: UUID): Tenant? {
        val tenant = tenants.findBySlug(slug)?.takeIf { it.isClaimingEnabled && it.isActive } ?: return null
        return if (members.findByAccount(tenant.id, accountId) != null) null else tenant
    }

    /**
     * Makes the Telegram link to open, valid once for [TOKEN_LIFETIME]. Only a hash of the token is stored, and any
     * unused token the account had for this organisation is deleted.
     */
    suspend fun start(accountId: UUID, tenant: Tenant): Started {
        val token = InviteTokens.generate()
        val expiresAt = clock.instant().plus(TOKEN_LIFETIME)

        db.transaction {
            members.deleteUnusedClaimTokens(accountId, tenant.id)
            members.saveClaimToken(MemberClaimToken(UUID.randomUUID(), accountId, tenant.id, InviteTokens.hash(token), expiresAt))
        }

        val username = identity.username()
        return Started("https://t.me/$username?start=$START_PREFIX$token", expiresAt)
    }

    /**
     * Called by the bot when [chatId] sends `/start claim_<token>`. Attaches the account the token was made
     * for to the unclaimed member whose `legacyTelegramChatId` is [chatId], and uses up the token.
     */
    suspend fun complete(token: String, chatId: String): ClaimResult {
        val result =
            try {
                db.transaction(retry = true) { completeOnce(token, chatId) }
            } catch (e: Exception) {
                if (!e.isDuplicate()) throw e
                // The unique index on (tenant, account): the account is already a member of this organisation
                Completed(ClaimOutcome.AlreadyMember)
            }

        if (result.outcome == ClaimOutcome.Claimed) {
            metrics.placesClaimed.add(1)
            result.accountId?.let { accountId ->
                // Send their booking notifications to this chat, unless their account already has one connected
                links.linkIfNone(accountId, chatId)
            }
        }

        return ClaimResult(result.outcome, result.memberName, result.organizationName)
    }

    private class Completed(val outcome: ClaimOutcome, val accountId: UUID? = null, val memberName: String? = null, val organizationName: String? = null)

    private suspend fun completeOnce(token: String, chatId: String): Completed {
        val now = clock.instant()

        // Locked, so a token is used at most once even if it is opened twice at the same moment
        val claim = members.lockUsableClaimToken(InviteTokens.hash(token), now) ?: return Completed(ClaimOutcome.NoSuchLink)

        val tenant = tenants.find(claim.tenantId)?.takeIf { it.isClaimingEnabled && it.isActive } ?: return Completed(ClaimOutcome.Unavailable)

        val places = members.lockUnclaimedByChat(tenant.id, chatId)
        if (places.size != 1) {
            // Leave the token unused, so they can still open it from the right chat
            return Completed(ClaimOutcome.NoMemberForChat, organizationName = tenant.name)
        }

        val place = places.single()
        // Always Member, never Admin: see the remarks on the class
        members.save(place.copy(accountId = claim.accountId, status = MemberStatus.Active, role = MemberRole.Member, updatedAt = now))
        members.saveClaimToken(claim.copy(usedAt = now))
        audit.write(tenant.id, place.id, "member.claimed", "Took over their place from the previous version.", "member", place.id)

        return Completed(ClaimOutcome.Claimed, claim.accountId, place.displayName, tenant.name)
    }

    companion object {
        const val START_PREFIX = "claim_"

        val TOKEN_LIFETIME: Duration = Duration.ofMinutes(10)
    }
}
