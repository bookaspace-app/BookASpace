package app.bookaspace.slices

import app.bookaspace.app.CoreServices
import app.bookaspace.notifications.TelegramBookingNotifier
import app.bookaspace.notifications.TelegramThrottle
import app.bookaspace.outbox.OutboxDispatcher
import app.bookaspace.outbox.OutboxHandler
import app.bookaspace.telegram.TelegramAccountLinks
import app.bookaspace.telegramlinks.TelegramLinker

/**
 * The Outbox slice: the dispatcher that does what the outbox says needs doing ([OutboxDispatcher]), the Telegram notifications,
 * the bot (`POST /Bot`), and connecting accounts to Telegram (`/Me/Telegram`).
 *
 * The dispatcher takes its handlers from `core.outboxHandlers`, which collects them from every slice.
 */
class OutboxSlice(val core: CoreServices) : Slice() {
    /** Connects accounts to Telegram chats: for the endpoints under `/Me/Telegram`, the bot, and the Members slice's `MemberClaims`. */
    val linker: TelegramLinker by lazy { TelegramLinker(core.repos, core.telegramIdentity, core.metrics, core.clock) }

    /** Links an account to a Telegram chat. The Members slice's `MemberClaims` uses it. */
    val telegramLinks: TelegramAccountLinks get() = linker

    /** Keeps what is sent to Telegram, all of it together, to what it allows a bot. */
    private val throttle: TelegramThrottle by lazy { TelegramThrottle(core.config) }

    private val notifier: TelegramBookingNotifier by lazy { TelegramBookingNotifier(core.repos, core.telegram, throttle, core.metrics) }

    override fun outboxHandlers(): List<OutboxHandler> = listOf(notifier)

    override fun backgroundJobs(): List<BackgroundJob> =
        listOf(
            BackgroundJob("outbox-dispatcher") {
                OutboxDispatcher(core.db, { core.outboxHandlers }, core.outboxSignal, core.outboxOptions, core.metrics, core.clock).run()
            },
        )
}
