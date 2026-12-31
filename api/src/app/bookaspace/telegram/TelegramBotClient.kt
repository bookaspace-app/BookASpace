package app.bookaspace.telegram

import app.bookaspace.app.HttpClients
import app.bookaspace.app.feignApi
import app.bookaspace.app.text
import feign.Headers
import feign.Param
import feign.RequestLine
import feign.Response
import io.ktor.client.HttpClient
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

/** Telegram said no, or something other than yes: [errorCode] is its `error_code` (the HTTP status if it said nothing else). */
class ApiRequestException(val errorCode: Int, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Telegram did not answer. The bot's token is in the address that is called, and the client's exceptions say the address, so nothing of [failure] but its kind
 * is kept: what is thrown here ends up in the logs, and in the outbox.
 */
class TelegramUnreachableException(method: String, failure: Exception) : IOException("Telegram did not answer $method: ${failure.javaClass.simpleName}")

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

@Serializable
private class SendMessageRequest(
    @SerialName("chat_id") val chatId: JsonPrimitive,
    val text: String,
    @SerialName("parse_mode") val parseMode: String? = null,
    @SerialName("reply_markup") val replyMarkup: ReplyMarkupBody? = null,
)

/** Both kinds of what goes with a message, with what is not for the kind left out. */
@Serializable
private class ReplyMarkupBody(
    val keyboard: List<List<KeyboardButton>>? = null,
    @SerialName("remove_keyboard") val removeKeyboard: Boolean? = null,
)

@Serializable
private class KeyboardButton(val text: String, @SerialName("request_contact") val requestContact: Boolean)

@Serializable
private class SetWebhookRequest(val url: String, @SerialName("secret_token") val secretToken: String? = null)

/** What the Bot API answers: `result` when it is `ok`, and `error_code` and `description` when it is not. */
@Serializable
private class Reply<T>(
    val ok: Boolean = false,
    val result: T? = null,
    @SerialName("error_code") val errorCode: Int? = null,
    val description: String? = null,
)

@Headers("Content-Type: application/json")
private interface TelegramApi {
    @RequestLine("POST /{method}")
    fun post(@Param("method") method: String, body: String): CompletableFuture<Response>

    @RequestLine("POST /getMe")
    fun getMe(): CompletableFuture<Response>
}

/**
 * The Bot API over HTTP, as much of it as the application uses: `sendMessage`, `getMe` and `setWebhook`, at
 * `https://api.telegram.org/bot{token}/{method}` with a JSON body. A reply that isn't `ok` is an
 * [ApiRequestException]. There are no retries here: the application's client has them, and the tests' has none.
 *
 * @param baseUrl Where the Bot API is, for a test that points it somewhere else.
 */
class TelegramBotClient(token: String, http: HttpClient, baseUrl: String = "https://api.telegram.org") {
    private val api = http.feignApi(TelegramApi::class.java, "$baseUrl/bot$token")

    suspend fun sendMessage(chatId: ChatId, text: String, parseMode: ParseMode? = null, replyMarkup: ReplyMarkup? = null): SentMessage {
        val request =
            SendMessageRequest(
                chatId = when (chatId) {
                    is ChatId.Id -> JsonPrimitive(chatId.id)
                    is ChatId.Username -> JsonPrimitive(chatId.name)
                },
                text = text,
                parseMode = parseMode?.wire,
                replyMarkup = when (replyMarkup) {
                    null -> null
                    is ReplyMarkup.RequestContactKeyboard -> ReplyMarkupBody(keyboard = listOf(listOf(KeyboardButton(replyMarkup.text, true))))
                    ReplyMarkup.RemoveKeyboard -> ReplyMarkupBody(removeKeyboard = true)
                },
            )
        val message = call<Message>("sendMessage", HttpClients.json.encodeToString(request))
        return SentMessage(message.messageId, message.chat.id, message.text)
    }

    /** Whether Telegram knows the bot, and what it is called. */
    suspend fun getMe(): TelegramUser = call<TelegramUser>("getMe")

    /** Tells Telegram where to send updates, and the secret to send with them (`X-Telegram-Bot-Api-Secret-Token`). */
    suspend fun setWebhook(url: String, secretToken: String? = null) {
        call<Boolean>("setWebhook", HttpClients.json.encodeToString(SetWebhookRequest(url, secretToken)))
    }

    private suspend inline fun <reified R> call(method: String, body: String? = null): R {
        val response =
            try {
                if (body == null) api.getMe().await() else api.post(method, body).await()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val failure = if (e is feign.RetryableException) e.cause as? Exception ?: e else e
                throw TelegramUnreachableException(method, failure)
            }

        val reply = runCatching { HttpClients.json.decodeFromString<Reply<R>>(response.text()) }.getOrNull()
        if (reply == null || !reply.ok) {
            throw ApiRequestException(reply?.errorCode ?: response.status(), reply?.description ?: "Request failed with status code ${response.status()}")
        }

        return reply.result as R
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
