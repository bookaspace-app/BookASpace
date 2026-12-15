package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.telegram.TelegramAccountLinks
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.outbox.OutboxHandler

/**
 * The Outbox slice: a stub, for the agent that ports it to fill in. This file is the only one of the foundation that the slice edits.
 *
 * It owns: `Outbox/OutboxDispatcher.cs`, `Notifications/…`, `Endpoints/Bot/…`, `TelegramLinks/…`, `Endpoints/Me/Telegram/…`, with their tests (`OutboxDispatcherTests`, `Telegram*Tests`, `BotTests`).
 *
 * The contracts are in the foundation: `OutboxHandler`, `OutboxOptions` (`core.outboxOptions`), `OutboxSignal` (`core.outboxSignal`), `OutboxWriter` (`core.outbox`),
 * the Telegram client (`core.telegram`, `core.telegramIdentity`) and `Update` (`telegram.Update`). The dispatcher is a [BackgroundJob] returned from [backgroundJobs]; it
 * takes its handlers from `core.outboxHandlers`, which collects them from every slice. `TelegramBookingNotifier` is this slice's own handler.
 * The bot endpoint completes claims through `core.slices.members.claims` (the Members slice).
 *
 * Put the slice's endpoints, services, handlers and jobs in files of their own (packages after the C# namespaces, in lower case), and only
 * register them below. Everything here is called already: nothing else has to be wired.
 */
class OutboxSlice(val core: CoreServices) : Slice() {
    /** Links an account to a Telegram chat. The Members slice's `MemberClaims` uses it: replace the `TODO` with the `TelegramLinker`. */
    val telegramLinks: TelegramAccountLinks
        get() = TODO("Outbox slice: TelegramLinker")

    override fun routes(r: Routes) {
        // TODO(Outbox): register the endpoints, by who may call them:
        //   r.anonymous { post<Request>("/Path", validator) { ... } }
        //   r.cookie(claim = "Phone") { get("/Path") { ... } }
        //   r.clerk { get("/Path") { ... } }
        //   r.tenant { get("/Path") { ... }; admin { post<Request>("/Path", validator) { ... } } }
    }

    override fun outboxHandlers(): List<OutboxHandler> = emptyList() // TODO(Outbox): the handlers of this slice's message types, if any

    override fun backgroundJobs(): List<BackgroundJob> = emptyList() // TODO(Outbox): BackgroundJob("name") { ... } for what runs for as long as the application does

    override fun startupChecks(): List<StartupCheck> = emptyList() // TODO(Outbox): what has to hold before requests are served
}
