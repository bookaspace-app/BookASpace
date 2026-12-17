package app.bookaspace.slices

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.me.export.get.registerMeExportGet
import app.bookaspace.endpoints.webhooks.clerk.post.registerWebhooksClerkPost
import app.bookaspace.http.Routes
import app.bookaspace.outbox.OutboxHandler

/**
 * The ClerkAccounts slice: what follows from signing in with Clerk: erasing an account when Clerk says it was deleted (`/Webhooks/Clerk`, Svix-signed) and
 * the copy of what is kept about the person (`/Me/Export`).
 *
 * Webhooks are `r.anonymous { post<…>("/Webhooks/Clerk", policy = RateLimitPolicies.WEBHOOK) { … } }`, and need the raw body: `ctx.call.receive<ByteArray>()` in an
 * endpoint that has no request class (the signature is of the exact bytes).
 */
class ClerkAccountsSlice(val core: CoreServices) : Slice() {
    override fun routes(r: Routes) {
        registerWebhooksClerkPost(r)
        registerMeExportGet(r)
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList()

    override fun backgroundJobs(): List<BackgroundJob> = emptyList()

    override fun startupChecks(): List<StartupCheck> = emptyList()
}
