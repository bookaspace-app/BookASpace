package app.bookaspace.testing

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** A message the fake received: to which chat, and what it said. */
data class SentMessage(val chatId: Long, val text: String)

/** Stand-in for the Telegram Bot API that records every message sent. It is the engine of the application's Telegram client ([engine]). */
class FakeTelegram {
    private val messageId = AtomicInteger()
    private val getMe = AtomicInteger()

    @Volatile
    private var resumed = CompletableDeferred<Unit>().also { it.complete(Unit) }

    val messages = ConcurrentLinkedQueue<SentMessage>()

    /** What the bot says it is called when asked. */
    @Volatile
    var botUsername: String = "bookaspace_test_bot"

    /** How many times the bot has been asked about itself. */
    val getMeCalls: Int get() = getMe.get()

    /** The body of every `setWebhook` call, oldest first. */
    val webhookRegistrations = ConcurrentLinkedQueue<JsonObject>()

    /** How long each request takes, to stand in for the round trip to Telegram. */
    @Volatile
    var latency: Duration = Duration.ZERO

    /** Chats that reject messages as if they had blocked the bot. */
    val blockedChatIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Chats that fail as if Telegram had a problem, so the message is worth trying again. */
    val failingChatIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Holds every message until [resume] is called. */
    fun pause() {
        resumed = CompletableDeferred()
    }

    fun resume() {
        resumed.complete(Unit)
    }

    val engine: HttpClientEngine = MockEngine { request ->
        val method = request.url.encodedPath.substringAfterLast('/').lowercase()
        val text = request.body.toByteArray().toString(Charsets.UTF_8)
        val body = if (text.isBlank()) null else kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
        val json = headersOf(HttpHeaders.ContentType, "application/json")

        fun ok(result: kotlinx.serialization.json.JsonElement) = respond(
            buildJsonObject {
                put("ok", true)
                put("result", result)
            }.toString(),
            HttpStatusCode.OK,
            json,
        )

        fun failure(status: HttpStatusCode, description: String) = respond(
            buildJsonObject {
                put("ok", false)
                put("error_code", status.value)
                put("description", description)
            }.toString(),
            status,
            json,
        )

        when (method) {
            "setwebhook" -> {
                webhookRegistrations.add(body!!)
                ok(JsonPrimitive(true))
            }

            "getme" -> {
                getMe.incrementAndGet()
                ok(
                    buildJsonObject {
                        put("id", 123456)
                        put("is_bot", true)
                        put("first_name", "BookASpace")
                        put("username", botUsername)
                    },
                )
            }

            "sendmessage" -> {
                resumed.await()
                if (latency > Duration.ZERO) delay(latency.toMillis())

                val chat = body!!.getValue("chat_id").jsonPrimitive
                val chatId = chat.content.toLong()
                when (chatId) {
                    in failingChatIds -> failure(HttpStatusCode.InternalServerError, "Internal Server Error")

                    in blockedChatIds -> failure(HttpStatusCode.Forbidden, "Forbidden: bot was blocked by the user")

                    else -> {
                        val messageText = body.getValue("text").jsonPrimitive.content
                        messages.add(SentMessage(chatId, messageText))
                        ok(
                            buildJsonObject {
                                put("message_id", messageId.incrementAndGet())
                                put("date", Instant.now().epochSecond)
                                put(
                                    "chat",
                                    buildJsonObject {
                                        put("id", chatId)
                                        put("type", "private")
                                    },
                                )
                                put("text", messageText)
                            },
                        )
                    }
                }
            }

            else -> respond("", HttpStatusCode.NotImplemented)
        }
    }

    /** Waits (up to ten seconds) until [count] messages have been sent, and returns the messages. */
    suspend fun waitForMessages(count: Int): List<SentMessage> {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (messages.size < count && System.nanoTime() < deadline) delay(50)
        return messages.toList()
    }
}
