package app.bookaspace.fbs.endpoints.bot.post

import app.bookaspace.fbs.claims.ClaimOutcome
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.telegram.ChatId
import app.bookaspace.fbs.telegram.Contact
import app.bookaspace.fbs.telegram.Message
import app.bookaspace.fbs.telegram.ParseMode
import app.bookaspace.fbs.telegram.ReplyMarkup
import app.bookaspace.fbs.telegram.Update
import app.bookaspace.fbs.telegramlinks.TelegramLinker
import java.security.MessageDigest
import org.slf4j.LoggerFactory

private const val SECRET_TOKEN_HEADER = "X-Telegram-Bot-Api-Secret-Token"

/** What the `/start` payload of a link to claim a place begins with (the Members slice's `MemberClaims.StartPrefix`). */
private const val CLAIM_START_PREFIX = "claim_"

private val log = LoggerFactory.getLogger("app.bookaspace.fbs.endpoints.bot.post.Endpoint")

/**
 * `POST /Bot`: what Telegram sends to the webhook.
 *
 * @param linker Connects a chat to an account, which is only there when signing in with Clerk is on (as is claiming a place, which the Members slice does).
 */
fun registerBotPost(r: Routes, linker: TelegramLinker?) {
    r.anonymous {
        post<Update>("/Bot") { handleUpdate(linker) }
    }
}

private suspend fun EndpointContext<Update>.handleUpdate(linker: TelegramLinker?) {
    // Anyone can reach this endpoint, so only accept updates that carry the secret Telegram was
    // given when the webhook was registered
    if (!hasValidSecretToken()) {
        log.warn("Rejected a Telegram update without a valid secret token")
        return sendUnauthorized()
    }

    val client = core.telegram
    val message = req.message
    val text = message?.text
    val contact = message?.contact

    when {
        // Linking a phone number to a chat lets that chat receive the number's login codes, so
        // it must be the sender's own number, shared from their own private chat. A contact can
        // be forwarded or made up, which is why the bot doesn't trust the phone number alone.
        message != null && contact != null && !sharedOwnContact(message, contact) -> {
            log.warn("Rejected a Telegram contact that isn't the sender's own")

            client.sendMessage(
                ChatId.Id(message.chat.id),
                "Please share your own phone number using the button below.",
                replyMarkup = ReplyMarkup.RequestContactKeyboard("Link account"),
            )
        }
        message != null && contact != null -> {
            val normalizedPhoneNumber = if (contact.phoneNumber.startsWith('+')) contact.phoneNumber.substring(1) else contact.phoneNumber

            if (normalizedPhoneNumber.length != 10) {
                log.warn("Normalized phone number length is incorrect for {}", normalizedPhoneNumber)
            }

            val user = core.userRepository.find { it.phone == normalizedPhoneNumber }
            if (user == null) {
                client.sendMessage(
                    ChatId.Id(message.chat.id),
                    "Thank you!\n\nYour number has not been whitelisted. Please approach your unit S3 for whitelisting.",
                    replyMarkup = ReplyMarkup.RemoveKeyboard,
                )
            } else {
                user.telegramChatId = message.chat.id.toString()

                core.userRepository.update(user)

                client.sendMessage(
                    ChatId.Id(message.chat.id),
                    "You've been successfully registered as ${user.name}!\n\n" +
                        "You may now use Telegram to authenticate with the Facility Booking System.\n\n" +
                        "Make a booking <a href=\"https://3sib-fbs.from.sg\">here</a>.",
                    ParseMode.Html,
                    replyMarkup = ReplyMarkup.RemoveKeyboard,
                )
            }
        }
        message != null && text == "/start" -> {
            client.sendMessage(
                ChatId.Id(message.chat.id),
                "<b>Welcome to 3SIB Facility Booking System</b>\n\nPlease link your Telegram account clicking the button below =)",
                ParseMode.Html,
                replyMarkup = ReplyMarkup.RequestContactKeyboard("Link account"),
            )
        }
        // "/start claim_<token>": somebody opened the link from POST /Claims/{slug}/Start, to claim their imported member
        message != null && text != null && text.startsWith("/start $CLAIM_START_PREFIX") && isPrivate(message.chat) && core.clerkOptions.enabled -> {
            val claims = core.slices.members.claims
            val token = text.substring("/start ".length).trim().substring(claims.startPrefix.length)
            val result = claims.complete(token, message.chat.id.toString())
            client.sendMessage(
                ChatId.Id(message.chat.id),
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
        message != null && text != null && text.startsWith("/start ") && isPrivate(message.chat) && linker != null -> {
            val name = linker.complete(text.substring("/start ".length).trim(), message.chat.id.toString())
            client.sendMessage(
                ChatId.Id(message.chat.id),
                if (name == null) "That link has expired or has been used already. Make a new one in the app." else "Connected to $name. You will be told about bookings here.",
            )
        }
        message != null -> {
            client.sendMessage(ChatId.Id(message.chat.id), "Unknown command :(")
        }
        else -> {
            log.info("Received unhandled update")
        }
    }

    sendStatus(200)
}

private fun isPrivate(chat: app.bookaspace.fbs.telegram.Chat): Boolean = chat.type == "private"

private fun EndpointContext<Update>.hasValidSecretToken(): Boolean {
    val received = header(SECRET_TOKEN_HEADER) ?: ""
    val expected = core.telegramOptions.webhookSecret

    // Compared in constant time, so the secret can't be guessed a character at a time
    return MessageDigest.isEqual(received.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))
}

private fun sharedOwnContact(message: Message, contact: Contact): Boolean {
    val sender = message.from
    return isPrivate(message.chat) && sender != null && contact.userId == sender.id
}
