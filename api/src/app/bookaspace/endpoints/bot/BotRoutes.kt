@file:OptIn(ExperimentalKtorApi::class)

package app.bookaspace.endpoints.bot

import app.bookaspace.app.CoreServices
import app.bookaspace.claims.ClaimOutcome
import app.bookaspace.claims.MemberClaims
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.members.MemberStatus
import app.bookaspace.telegram.Chat
import app.bookaspace.telegram.ChatId
import app.bookaspace.telegram.Contact
import app.bookaspace.telegram.Message
import app.bookaspace.telegram.ParseMode
import app.bookaspace.telegram.ReplyMarkup
import app.bookaspace.telegram.Update
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.openapi.hide
import io.ktor.server.routing.post
import io.ktor.utils.io.ExperimentalKtorApi
import java.security.MessageDigest
import org.slf4j.LoggerFactory

private const val SECRET_TOKEN_HEADER = "X-Telegram-Bot-Api-Secret-Token"

private val log = LoggerFactory.getLogger("app.bookaspace.endpoints.bot.BotRoutes")

/**
 * `POST /bot`: what Telegram sends to the webhook. Anyone can reach it, so only updates that carry the secret Telegram was given when the webhook was
 * registered are read.
 *
 * Connecting a chat to an account and claiming a place are for signing in with Clerk, so they are only there when it is on.
 */
fun Route.botRoutes(core: CoreServices) {
    val expectedSecret = core.settings.telegram.webhookSecret.toByteArray(Charsets.UTF_8)
    val client = core.telegram
    val members = core.repos.members

    suspend fun reply(chat: Chat, text: String, parseMode: ParseMode? = null, replyMarkup: ReplyMarkup? = null) {
        client.sendMessage(ChatId.Id(chat.id), text, parseMode, replyMarkup)
    }

    post("/bot") {
        // Compared in constant time, so the secret can't be guessed a character at a time
        val received = (call.request.header(SECRET_TOKEN_HEADER) ?: "").toByteArray(Charsets.UTF_8)
        if (!MessageDigest.isEqual(received, expectedSecret)) {
            log.warn("Rejected a Telegram update without a valid secret token")
            return@post call.respond(HttpStatusCode.Unauthorized)
        }

        val message = call.receive<Update>().message
        val text = message?.text
        val contact = message?.contact

        when {
            // Linking a phone number to a chat lets that chat receive the number's login codes, so it must be the sender's own number, shared from their own
            // private chat. A contact can be forwarded or made up, which is why the bot doesn't trust the phone number alone.
            message != null && contact != null && !sharedOwnContact(message, contact) -> {
                log.warn("Rejected a Telegram contact that isn't the sender's own")
                reply(message.chat, "Please share your own phone number using the button below.", replyMarkup = ReplyMarkup.RequestContactKeyboard("Link account"))
            }
            message != null && contact != null -> {
                val phone = contact.phoneNumber.removePrefix("+")
                if (phone.length != 10) {
                    log.warn("Normalized phone number length is incorrect for {}", phone)
                }

                val tenant = core.phoneUsers.slug?.let { core.repos.tenants.findBySlug(it) }
                val member = tenant?.let { members.findByPhone(it.id, PhoneNumbers.toStored(phone) ?: "") }?.takeIf { it.status != MemberStatus.Removed }
                if (member == null) {
                    reply(
                        message.chat,
                        "Thank you!\n\nYour number has not been added. Please ask your administrator to add you.",
                        replyMarkup = ReplyMarkup.RemoveKeyboard,
                    )
                } else {
                    members.save(member.copy(legacyTelegramChatId = message.chat.id.toString(), updatedAt = core.clock.instant()))
                    reply(
                        message.chat,
                        "You've been successfully registered as ${member.displayName}!\n\n" +
                            "You may now use Telegram to authenticate with the Facility Booking System.\n\n" +
                            "Make a booking <a href=\"https://bookaspace.app\">here</a>.",
                        ParseMode.Html,
                        ReplyMarkup.RemoveKeyboard,
                    )
                }
            }
            message != null && text == "/start" -> {
                reply(
                    message.chat,
                    "<b>Welcome to the Facility Booking System</b>\n\nPlease link your Telegram account clicking the button below =)",
                    ParseMode.Html,
                    ReplyMarkup.RequestContactKeyboard("Link account"),
                )
            }
            // "/start claim_<token>": somebody opened the link from POST /claims/{slug}/start, to claim their imported member
            message != null && text != null && text.startsWith("/start ${MemberClaims.START_PREFIX}") && message.chat.isPrivate && core.settings.clerk.enabled -> {
                val claims = core.claims
                val token = text.substring("/start ".length).trim().substring(claims.startPrefix.length)
                val result = claims.complete(token, message.chat.id.toString())
                reply(
                    message.chat,
                    when (result.outcome) {
                        ClaimOutcome.Claimed -> "Welcome back, ${result.memberName}! You are in ${result.organizationName} now, so you can sign in with your account."
                        ClaimOutcome.NoMemberForChat ->
                            "This chat is not linked to anyone in ${result.organizationName}. Open the link from the Telegram account you used before, or ask an admin to add you."
                        ClaimOutcome.AlreadyMember -> "You are in that organization already."
                        ClaimOutcome.Unavailable -> "Claiming is not available for that organization."
                        else -> "That link has expired or has been used already. Make a new one in the app."
                    },
                )
            }
            // Opened from the link the app makes for connecting an account: the bot is told which account by the token
            message != null && text != null && text.startsWith("/start ") && message.chat.isPrivate && core.settings.clerk.enabled -> {
                val name = core.linker.complete(text.substring("/start ".length).trim(), message.chat.id.toString())
                reply(
                    message.chat,
                    if (name == null) "That link has expired or has been used already. Make a new one in the app." else "Connected to $name. You will be told about bookings here.",
                )
            }
            message != null -> reply(message.chat, "Unknown command :(")
            else -> log.info("Received unhandled update")
        }

        call.respond(HttpStatusCode.OK)
    }.hide()
}

private val Chat.isPrivate: Boolean get() = type == "private"

private fun sharedOwnContact(message: Message, contact: Contact): Boolean = message.chat.isPrivate && message.from != null && contact.userId == message.from.id
