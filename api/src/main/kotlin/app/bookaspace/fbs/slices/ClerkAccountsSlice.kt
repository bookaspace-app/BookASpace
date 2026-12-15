package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The ClerkAccounts slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Auth/Clerk/AccountErasure.cs`, `Auth/Clerk/SvixSignature.cs`, `Endpoints/Webhooks/…`, `Endpoints/Me/Export/…`, and the tests of `Me/Get` (`Endpoints/Me/Get` itself is already ported, see `FoundationSlice`), `ClerkAuthTests`, `ClerkWebhookTests`, `SvixSignatureTests`.
 *
 * `ClerkOptions` (`core.clerkOptions`, which has `webhookSecret`), `CurrentAccount` and the Clerk scheme are ported. Webhooks are `r.anonymous { post<…>("/Webhooks/Clerk", policy = RateLimitPolicies.WEBHOOK) { … } }`,
 * and need the raw body: `ctx.call.receive<ByteArray>()` in an endpoint that has no request class (the signature is of the exact bytes).
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class ClerkAccountsSlice(val core: CoreServices) : Slice() {
    override fun routes(r: Routes) {
        // TODO(ClerkAccounts): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(ClerkAccounts): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(ClerkAccounts): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(ClerkAccounts): what has to hold before requests are served
}
