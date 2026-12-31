package app.bookaspace.endpoints

import app.bookaspace.testing.ApiFactory
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Each test has an API of its own: what they look at is what was sent to the one Telegram. */
class BotTests {
    private val ownChatId = 9001L
    private val someoneElsesId = 7777L

    private val factory = DatabaseApiFactory()

    @AfterTest
    fun close() = factory.close()

    /** The booker's Telegram chat ID, as stored. */
    private suspend fun bookerChatId(): String? = factory.telegramChatIdOf(Users.BOOKER)

    /** A Telegram update in which the sender shares the booker's number from a chat. */
    private fun contactUpdate(sender: Long = ownChatId, contactUserId: Long? = ownChatId, chatType: String = "private"): JsonObject {
        val contact =
            buildJsonObject {
                put("phone_number", "+${Users.BOOKER}")
                put("first_name", "Booker")
                if (contactUserId != null) put("user_id", contactUserId)
            }

        return buildJsonObject {
            put("update_id", 1)
            put(
                "message",
                buildJsonObject {
                    put("message_id", 1)
                    put("date", Instant.now().epochSecond)
                    put(
                        "chat",
                        buildJsonObject {
                            put("id", sender)
                            put("type", chatType)
                        },
                    )
                    put(
                        "from",
                        buildJsonObject {
                            put("id", sender)
                            put("is_bot", false)
                            put("first_name", "Sender")
                        },
                    )
                    put("contact", contact)
                },
            )
        }
    }

    private suspend fun post(update: JsonObject, secret: String? = ApiFactory.TELEGRAM_WEBHOOK_SECRET): HttpResponse = factory.createClient().post("/bot") {
        contentType(ContentType.Application.Json)
        setBody(update.toString())
        if (secret != null) header("X-Telegram-Bot-Api-Secret-Token", secret)
    }

    private fun HttpResponse.ensureSuccess() = assertTrue(status.value in 200..299, "Expected success but found $status")

    @Test
    fun `The webhook is registered with the secret token`() = runBlocking {
        factory.createClient()

        val registration = factory.telegram.webhookRegistrations.single()

        assertEquals("https://bookaspace.test/bot", registration.getValue("url").jsonPrimitive.content)
        assertEquals(ApiFactory.TELEGRAM_WEBHOOK_SECRET, registration.getValue("secret_token").jsonPrimitive.content)
    }

    @Test
    fun `A start command as Telegram sends it is accepted`() = runBlocking {
        // Telegram marks /start with an entity type of "bot_command". Binding has to accept that,
        // or the webhook answers 400 and every later update waits behind it.
        val update =
            buildJsonObject {
                put("update_id", 2)
                put(
                    "message",
                    buildJsonObject {
                        put("message_id", 2)
                        put("date", Instant.now().epochSecond)
                        put(
                            "chat",
                            buildJsonObject {
                                put("id", ownChatId)
                                put("type", "private")
                            },
                        )
                        put(
                            "from",
                            buildJsonObject {
                                put("id", ownChatId)
                                put("is_bot", false)
                                put("first_name", "Sender")
                            },
                        )
                        put("text", "/start")
                        put(
                            "entities",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("offset", 0)
                                        put("length", 6)
                                        put("type", "bot_command")
                                    },
                                ),
                            ),
                        )
                    },
                )
            }

        val response = post(update)

        response.ensureSuccess()
        val messages = factory.telegram.waitForMessages(1)
        assertTrue(messages[0].text.contains("Welcome"))
    }

    @Test
    fun `Sharing your own contact links the chat`() = runBlocking {
        val response = post(contactUpdate())

        response.ensureSuccess()
        assertEquals(ownChatId.toString(), bookerChatId())
        val messages = factory.telegram.waitForMessages(1)
        assertEquals(ownChatId, messages[0].chatId)
        assertTrue(messages[0].text.contains("successfully registered"))
    }

    @Test
    fun `Updates without the secret token are rejected`() = runBlocking {
        val before = bookerChatId()

        val response = post(contactUpdate(), secret = null)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(before, bookerChatId())
        assertTrue(factory.telegram.messages.isEmpty())
    }

    @Test
    fun `Updates with the wrong secret token are rejected`() = runBlocking {
        val before = bookerChatId()

        val response = post(contactUpdate(), secret = "not-the-secret-0123456789")

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(before, bookerChatId())
        assertTrue(factory.telegram.messages.isEmpty())
    }

    @Test
    fun `Someone elses contact cannot be linked`() = runBlocking {
        val before = bookerChatId()

        // The sender shares a contact that belongs to a different Telegram user
        val response = post(contactUpdate(contactUserId = someoneElsesId))

        response.ensureSuccess()
        assertEquals(before, bookerChatId())
        val messages = factory.telegram.waitForMessages(1)
        assertEquals(ownChatId, messages[0].chatId)
        assertTrue(messages[0].text.contains("share your own phone number"))
    }

    @Test
    fun `A contact that is only a phone number cannot be linked`() = runBlocking {
        val before = bookerChatId()

        // A contact typed into an address book isn't tied to a Telegram user, so it has no user ID
        val response = post(contactUpdate(contactUserId = null))

        response.ensureSuccess()
        assertEquals(before, bookerChatId())
    }

    @Test
    fun `Contacts shared in group chats cannot be linked`() = runBlocking {
        val before = bookerChatId()

        val response = post(contactUpdate(chatType = "group"))

        response.ensureSuccess()
        assertEquals(before, bookerChatId())
    }
}
