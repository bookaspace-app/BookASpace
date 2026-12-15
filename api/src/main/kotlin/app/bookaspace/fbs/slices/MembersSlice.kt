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
 * The Members slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Endpoints/Org/Members/…`, `Endpoints/Org/Invites/…`, `Endpoints/Invites/…`, `Endpoints/Claims/…`, `Claims/…` (`MemberClaims`, `MemberPromotions`), with their tests.
 *
 * The Bot endpoint (Outbox slice) completes claims through [claims]: return your `MemberClaims` as a `MemberClaimsContract` from there. `MemberClaims` needs to link accounts to
 * Telegram chats: `core.slices.outbox.telegramLinks`. `core.quotas.checkMember`, `InviteTokens`, `MemberNames`, `MemberPhones` are the foundation's.
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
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
