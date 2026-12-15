package app.bookaspace.fbs.telegram

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What Telegram sends to the bot's webhook: only what the bot reads, in Telegram's own (snake_case) names; the rest of an update is ignored. The
 * serial names are those of the Telegram.Bot classes the C# bound it to, which is what the binder's messages say.
 */
@Serializable
@SerialName("Telegram.Bot.Types.Update")
class Update(
    @SerialName("update_id") val updateId: Long = 0,
    val message: Message? = null,
)

@Serializable
@SerialName("Telegram.Bot.Types.Message")
class Message(
    @SerialName("message_id") val messageId: Long = 0,
    val date: Long = 0,
    val chat: Chat = Chat(),
    val from: TelegramUser? = null,
    val text: String? = null,
    val contact: Contact? = null,
)

@Serializable
@SerialName("Telegram.Bot.Types.Chat")
class Chat(
    val id: Long = 0,
    /** `private`, `group`, `supergroup` or `channel`. */
    val type: String = "",
)

@Serializable
@SerialName("Telegram.Bot.Types.User")
class TelegramUser(
    val id: Long = 0,
    @SerialName("is_bot") val isBot: Boolean = false,
    @SerialName("first_name") val firstName: String = "",
    val username: String? = null,
)

@Serializable
@SerialName("Telegram.Bot.Types.Contact")
class Contact(
    @SerialName("phone_number") val phoneNumber: String = "",
    @SerialName("first_name") val firstName: String = "",
    @SerialName("user_id") val userId: Long? = null,
)
