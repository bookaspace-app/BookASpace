package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.claims.MemberClaimsContract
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
    /** What the bot needs of claiming a place. Replace the `TODO` with `MemberClaims`. */
    val claims: MemberClaimsContract
        get() = TODO("Members slice: MemberClaims")

    override fun routes(r: Routes) {
        // TODO(Members): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(Members): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(Members): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(Members): what has to hold before requests are served
}
