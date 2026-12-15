package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.claims.MemberClaims
import app.bookaspace.fbs.claims.MemberClaimsContract
import app.bookaspace.fbs.claims.MemberPromotions
import app.bookaspace.fbs.endpoints.claims.registerClaims
import app.bookaspace.fbs.endpoints.invites.registerInviteLinks
import app.bookaspace.fbs.endpoints.org.invites.registerOrgInvites
import app.bookaspace.fbs.endpoints.org.members.registerOrgMembers
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The Members slice: the people in an organisation, invite links, and claiming a place from before accounts (`/t/{slug}/Members`, `/t/{slug}/Invites`, `/Invites`,
 * `/Claims`), with [MemberClaims] and [MemberPromotions].
 *
 * The Bot endpoint (Outbox slice) completes claims through [claims]. [MemberClaims] links accounts to Telegram chats through `core.slices.outbox.telegramLinks`.
 */
class MembersSlice(val core: CoreServices) : Slice() {
    /** What the bot needs of claiming a place. */
    val claims: MemberClaimsContract get() = memberClaims

    private val memberClaims: MemberClaims by lazy {
        MemberClaims(core.db, core.telegramIdentity, core.metrics, core.clock, core.audit) { core.slices.outbox.telegramLinks }
    }

    /** Makes an active member an admin, for the `promote-admin` command (the migrator's). */
    val promotions: MemberPromotions by lazy { MemberPromotions(core.db) }

    override fun routes(r: Routes) {
        registerOrgMembers(r)
        registerOrgInvites(r)
        registerInviteLinks(r)
        registerClaims(r, memberClaims)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = emptyList()

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
