package app.bookaspace.testing

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Updates as Telegram sends them to the bot's webhook. */
object BotUpdates {
    /** A message with text, sent from a chat with the sender. */
    fun text(text: String, chat: Long = 5551, chatType: String = "private"): JsonObject = buildJsonObject {
        put("update_id", 1)
        put(
            "message",
            buildJsonObject {
                put("message_id", 1)
                put("date", Instant.now().epochSecond)
                put(
                    "chat",
                    buildJsonObject {
                        put("id", chat)
                        put("type", chatType)
                    },
                )
                put(
                    "from",
                    buildJsonObject {
                        put("id", chat)
                        put("is_bot", false)
                        put("first_name", "Sender")
                    },
                )
                put("text", text)
            },
        )
    }

    /** Sends the update to the bot the way Telegram does, with the secret it was given. */
    suspend fun ApiFactory.postToBot(update: JsonObject, secret: String? = ApiFactory.TELEGRAM_WEBHOOK_SECRET): HttpResponse {
        val client = createClient()
        return client.post("/bot") {
            contentType(ContentType.Application.Json)
            setBody(update.toString())
            if (secret != null) header("X-Telegram-Bot-Api-Secret-Token", secret)
        }
    }
}
