package app.bookaspace.fbs.telegram

import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Telegram said no, or something other than yes: [errorCode] is its `error_code` (the HTTP status if it said nothing else). */
class ApiRequestException(val errorCode: Int, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Who a message goes to: a chat by number, or a channel by `@name`. */
sealed interface ChatId {
    data class Id(val id: Long) : ChatId

    data class Username(val name: String) : ChatId

    companion object {
        /** A chat id as it is kept (text): the number it is, or else a name. */
        fun of(text: String): ChatId = text.toLongOrNull()?.let { Id(it) } ?: Username(text)
    }
}

enum class ParseMode(val wire: String) { Html("HTML"), Markdown("Markdown"), MarkdownV2("MarkdownV2") }

/** What goes with a message: a keyboard that asks for the person's contact, or takes it away. */
sealed interface ReplyMarkup {
    /** `KeyboardButton.WithRequestContact(text)` in one row. */
    class RequestContactKeyboard(val text: String) : ReplyMarkup

    /** `new ReplyKeyboardRemove()` */
    data object RemoveKeyboard : ReplyMarkup
}

/** What Telegram says a message is, as far as the application looks. */
class SentMessage(val messageId: Long, val chatId: Long?, val text: String?)

/** What Telegram says the bot is. */
class BotUser(val id: Long, val isBot: Boolean, val firstName: String, val username: String?)

/**
 * The Bot API over HTTP, as much of it as the application uses: `sendMessage`, `getMe` and `setWebhook`, at
 * `https://api.telegram.org/bot{token}/{method}` with a JSON body. A reply that isn't `ok` is an [ApiRequestException]. There are no retries here:
 * the application's client has them (the standard resilience handler of the C# service defaults), and the tests' has none.
 *
 * @param baseUrl Where the Bot API is, for a test that points it somewhere else.
 */
class TelegramBotClient(private val token: String, private val http: HttpClient, private val baseUrl: String = "https://api.telegram.org") {
    suspend fun sendMessage(chatId: ChatId, text: String, parseMode: ParseMode? = null, replyMarkup: ReplyMarkup? = null): SentMessage {
        val result = call(
            "sendMessage",
            buildJsonObject {
                when (chatId) {
                    is ChatId.Id -> put("chat_id", chatId.id)
                    is ChatId.Username -> put("chat_id", chatId.name)
                }
                put("text", text)
                if (parseMode != null) put("parse_mode", parseMode.wire)
                when (replyMarkup) {
                    null -> {}
                    is ReplyMarkup.RequestContactKeyboard -> put(
                        "reply_markup",
                        buildJsonObject {
                            put(
                                "keyboard",
                                JsonArray(listOf(JsonArray(listOf(buildJsonObject { put("text", replyMarkup.text); put("request_contact", true) })))),
                            )
                        },
                    )
                    ReplyMarkup.RemoveKeyboard -> put("reply_markup", buildJsonObject { put("remove_keyboard", true) })
                }
            },
        ).jsonObject
        return SentMessage(
            result["message_id"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0,
            (result["chat"] as? JsonObject)?.get("id")?.jsonPrimitive?.content?.toLongOrNull(),
            (result["text"] as? JsonPrimitive)?.content,
        )
    }

    /** Whether Telegram knows the bot, and what it is called. */
    suspend fun getMe(): BotUser {
        val result = call("getMe", null).jsonObject
        return BotUser(
            result["id"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0,
            result["is_bot"]?.jsonPrimitive?.booleanOrNull ?: false,
            result["first_name"]?.jsonPrimitive?.content ?: "",
            (result["username"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
        )
    }

    /** Tells Telegram where to send updates, and the secret to send with them (`X-Telegram-Bot-Api-Secret-Token`). */
    suspend fun setWebhook(url: String, secretToken: String? = null) {
        call(
            "setWebhook",
            buildJsonObject {
                put("url", url)
                if (secretToken != null) put("secret_token", secretToken)
            },
        )
    }

    private suspend fun call(method: String, body: JsonObject?): JsonElement {
        val response =
            try {
                http.post("$baseUrl/bot$token/$method") {
                    contentType(ContentType.Application.Json)
                    setBody((body ?: JsonObject(emptyMap())).toString())
                }
            } catch (e: CancellationException) {
                throw e
            }

        val text = response.bodyAsText()
        val reply = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
        val ok = reply?.get("ok")?.jsonPrimitive?.booleanOrNull
        if (reply == null || ok != true) {
            val code = reply?.get("error_code")?.jsonPrimitive?.intOrNull ?: response.status.value
            val description = reply?.get("description")?.jsonPrimitive?.content ?: "Request failed with status code ${response.status.value}"
            throw ApiRequestException(code, description)
        }

        return reply["result"] ?: JsonNull
    }
}

/** The bot's own name, which the link for connecting an account opens, kept once it is known. */
class TelegramBotIdentity(private val bot: TelegramBotClient, private val configuredUsername: String?) {
    @Volatile
    private var username: String? = null

    suspend fun username(): String {
        username?.let { return it }
        val configured = configuredUsername
        val found =
            if (configured.isNullOrBlank()) bot.getMe().username ?: throw IllegalStateException("The bot has no username.") else configured.trimStart('@')
        username = found
        return found
    }
}
