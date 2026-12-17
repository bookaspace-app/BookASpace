package app.bookaspace.slices

import app.bookaspace.app.CoreServices
import app.bookaspace.claims.MemberClaims
import app.bookaspace.claims.MemberPromotions
import app.bookaspace.outbox.OutboxHandler

/**
 * The Members slice: the people in an organisation, invite links, and claiming a place from before accounts (`/t/{slug}/Members`, `/t/{slug}/Invites`, `/Invites`,
 * `/Claims`, written as Ktor routes in `endpoints/org/members/MembersRoutes.kt`), with [MemberClaims] and [MemberPromotions].
 *
 * The Bot endpoint (Outbox slice) completes claims through [claims]. [MemberClaims] links accounts to Telegram chats through `core.slices.outbox.telegramLinks`.
 */
class MembersSlice(val core: CoreServices) : Slice() {
    /** Claiming a place, which the bot completes. */
    val claims: MemberClaims by lazy { MemberClaims(core.db, core.telegramIdentity, core.metrics, core.clock, core.audit) { core.slices.outbox.telegramLinks } }

    /** Makes an active member an admin, for the `promote-admin` command (the migrator's). */
    val promotions: MemberPromotions by lazy { MemberPromotions(core.db) }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = emptyList()

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
