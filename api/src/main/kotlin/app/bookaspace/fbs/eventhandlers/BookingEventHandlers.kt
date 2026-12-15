package app.bookaspace.fbs.eventhandlers

import app.bookaspace.fbs.entities.User
import app.bookaspace.fbs.events.BookingCreatedEvent
import app.bookaspace.fbs.events.BookingDeletedEvent
import app.bookaspace.fbs.events.BookingUpdatedEvent
import app.bookaspace.fbs.events.EventHandler
import app.bookaspace.fbs.repository.UserRepository
import app.bookaspace.fbs.telegram.ChatId
import app.bookaspace.fbs.telegram.ParseMode
import app.bookaspace.fbs.telegram.TelegramBotClient
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Tells people on Telegram about a booking, the way it was done before changes were written to the outbox in the same transaction as the change.
 * The application has the events that call these turned off (`EventOptions`), so nothing runs them.
 */
internal object BookingMessages {
    /** `HtmlEncoder.Encode`: what `<>&'"+` and anything outside printable ASCII is written as, in the numeric form that .NET uses. */
    fun encode(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == '<'.code -> out.append("&lt;")
                cp == '>'.code -> out.append("&gt;")
                cp == '&'.code -> out.append("&amp;")
                cp == '"'.code -> out.append("&quot;")
                cp == '\''.code || cp == '+'.code || cp < 0x20 || cp > 0x7E -> out.append("&#x").append(cp.toString(16).uppercase()).append(';')
                else -> out.appendCodePoint(cp)
            }
        }

        return out.toString()
    }

    private val full = DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy HH:mm", Locale.ROOT)

    /** `{value:f}` of a time in the server's local time zone (`ToLocalTime`). Nothing is written for no time. */
    fun time(value: OffsetDateTime?): String = value?.atZoneSameInstant(ZoneId.systemDefault())?.format(full) ?: ""

    fun descriptionOf(description: String?): String = if (description.isNullOrBlank()) "" else "\n${encode(description)}"

    /** Those who hear about a booking apart from whoever it is about: the whole of the "All" group, and those of the booker's unit who asked for their unit's. */
    fun subscribers(users: List<User>, bookedBy: User, phone: String?): List<User> =
        users
            .filter { !it.telegramChatId.isNullOrBlank() }
            .filter { it.phone != phone }
            .filter { it.notificationGroup == "All" || (it.notificationGroup == "Unit" && it.unit == bookedBy.unit) }

    suspend fun send(bot: TelegramBotClient, user: User, subscribed: List<User>, message: String) {
        bot.sendMessage(ChatId.of(user.telegramChatId!!), message, ParseMode.Html)

        coroutineScope {
            subscribed.map { u -> async { bot.sendMessage(ChatId.of(u.telegramChatId!!), message, ParseMode.Html) } }.awaitAll()
        }
    }
}

class BookingCreatedEventHandler(private val userRepository: UserRepository, private val bot: TelegramBotClient) : EventHandler<BookingCreatedEvent> {
    override suspend fun handle(event: BookingCreatedEvent) {
        val users = userRepository.getList()
        val user = userRepository.get { it.phone == event.userPhone }
        val subscribed = BookingMessages.subscribers(users, user, event.userPhone)

        val message = listOf(
            "<b>CREATED</b> · <b>${event.facilityName ?: ""}</b>",
            "${BookingMessages.encode(event.conduct ?: "")}",
            "${BookingMessages.time(event.startDateTime)} – ${BookingMessages.time(event.endDateTime)}",
            "POC: ${BookingMessages.encode(event.pocName ?: "")}, ${BookingMessages.encode(event.pocPhone ?: "")}",
            "Booked by: ${user.unit ?: ""} / ${user.name ?: ""}, ${user.phone ?: ""}${BookingMessages.descriptionOf(event.description)}",
            "Ref: ${event.id}",
        ).joinToString("\n")

        BookingMessages.send(bot, user, subscribed, message)
    }
}

class BookingUpdatedEventHandler(private val userRepository: UserRepository, private val bot: TelegramBotClient) : EventHandler<BookingUpdatedEvent> {
    override suspend fun handle(event: BookingUpdatedEvent) {
        val users = userRepository.getList()
        val user = userRepository.get { it.phone == event.userPhone }
        val subscribed = BookingMessages.subscribers(users, user, event.userPhone)

        // Point out when the time slot moved, so nobody turns up at the old time
        val previously =
            if (event.previousStartDateTime == null || event.previousEndDateTime == null) {
                ""
            } else {
                "\nWas: ${BookingMessages.time(event.previousStartDateTime)} – ${BookingMessages.time(event.previousEndDateTime)}"
            }

        val message = listOf(
            "<b>UPDATED</b> · <b>${event.facilityName ?: ""}</b>",
            "${BookingMessages.encode(event.conduct ?: "")}",
            "${BookingMessages.time(event.startDateTime)} – ${BookingMessages.time(event.endDateTime)}$previously",
            "POC: ${BookingMessages.encode(event.pocName ?: "")}, ${BookingMessages.encode(event.pocPhone ?: "")}",
            "Updated by: ${user.unit ?: ""} / ${user.name ?: ""}, ${user.phone ?: ""}${BookingMessages.descriptionOf(event.description)}",
            "Ref: ${event.id}",
        ).joinToString("\n")

        BookingMessages.send(bot, user, subscribed, message)
    }
}

class BookingDeletedEventHandler(private val userRepository: UserRepository, private val bot: TelegramBotClient) : EventHandler<BookingDeletedEvent> {
    override suspend fun handle(event: BookingDeletedEvent) {
        val users = userRepository.getList()
        val user = userRepository.get { it.phone == event.userPhone }
        val cancelledBy = users.filter { it.phone == event.cancelledByPhone }.let {
            if (it.size > 1) throw IllegalStateException("Sequence contains more than one matching element")
            it.firstOrNull()
        } ?: user
        val subscribed = BookingMessages.subscribers(users, user, event.userPhone)

        val message = listOf(
            "<b>CANCELLED</b> · <b>${event.facilityName ?: ""}</b>",
            "${BookingMessages.encode(event.conduct ?: "")}",
            "${BookingMessages.time(event.startDateTime)} – ${BookingMessages.time(event.endDateTime)}",
            "POC: ${BookingMessages.encode(event.pocName ?: "")}, ${BookingMessages.encode(event.pocPhone ?: "")}",
            "Cancelled by: ${cancelledBy.unit ?: ""} / ${cancelledBy.name ?: ""}, ${cancelledBy.phone ?: ""}${BookingMessages.descriptionOf(event.description)}",
            "Ref: ${event.id}",
        ).joinToString("\n")

        BookingMessages.send(bot, user, subscribed, message)
    }
}
