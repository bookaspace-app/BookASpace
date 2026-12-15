package app.bookaspace.fbs.slices

import app.bookaspace.fbs.app.CoreServices
import app.bookaspace.fbs.endpoints.bot.post.registerBotPost
import app.bookaspace.fbs.endpoints.me.telegram.registerMeTelegram
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.notifications.TelegramBookingNotifier
import app.bookaspace.fbs.notifications.TelegramThrottle
import app.bookaspace.fbs.outbox.OutboxDispatcher
import app.bookaspace.fbs.outbox.OutboxHandler
import app.bookaspace.fbs.telegram.TelegramAccountLinks
import app.bookaspace.fbs.telegramlinks.TelegramLinker

/**
 * The Outbox slice: the dispatcher that does what the outbox says needs doing (`Outbox/OutboxDispatcher.cs`), the Telegram notifications
 * (`Notifications/…`), the bot (`Endpoints/Bot/…`), and connecting accounts to Telegram (`TelegramLinks/…`, `Endpoints/Me/Telegram/…`).
 *
 * The dispatcher takes its handlers from `core.outboxHandlers`, which collects them from every slice.
 */
class OutboxSlice(val core: CoreServices) : Slice() {
    /** Connects accounts to Telegram chats: for the endpoints under `/Me/Telegram`, the bot, and the Members slice's `MemberClaims`. */
    val linker: TelegramLinker by lazy { TelegramLinker(core.db, core.telegramIdentity, core.metrics, core.clock) }

    /** Links an account to a Telegram chat. The Members slice's `MemberClaims` uses it. */
    val telegramLinks: TelegramAccountLinks get() = linker

    /** Keeps what is sent to Telegram, all of it together, to what it allows a bot. */
    private val throttle: TelegramThrottle by lazy { TelegramThrottle(core.config) }

    private val notifier: TelegramBookingNotifier by lazy { TelegramBookingNotifier(core.db, core.telegram, throttle, core.metrics) }

    override fun routes(r: Routes) {
        // Linking and claiming are for signing in with Clerk, so they are only there when it is on
        registerBotPost(r, if (core.clerkOptions.enabled) linker else null)
        registerMeTelegram(r, linker)
    }

    override fun outboxHandlers(): List<OutboxHandler> = listOf(notifier)

    override fun backgroundJobs(): List<BackgroundJob> =
        listOf(
            BackgroundJob("outbox-dispatcher") {
                OutboxDispatcher(core.db, { core.outboxHandlers }, core.outboxSignal, core.outboxOptions, core.metrics, core.clock).run()
            },
        )
}
