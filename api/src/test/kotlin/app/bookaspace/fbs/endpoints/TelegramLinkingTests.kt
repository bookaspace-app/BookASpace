package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TelegramLink
import app.bookaspace.fbs.data.entities.TelegramLinks
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.testing.BotUpdates
import app.bookaspace.fbs.testing.BotUpdates.postToBot
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.FbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Connecting an account to a Telegram chat from the app, and being told about bookings there. Each test has an API of its own, as the C#
 * `[ClassDataSource]` made one for each test.
 */
class TelegramLinkingTests {
    private val factory = ClerkFbsApiFactory()

    @AfterTest
    fun close() = factory.close()

    private fun update(text: String, chat: Long = 5551, chatType: String = "private"): JsonObject = BotUpdates.text(text, chat, chatType)

    private suspend fun bot(update: JsonObject, secret: String? = FbsApiFactory.TELEGRAM_WEBHOOK_SECRET): HttpResponse = factory.postToBot(update, secret)

    private fun HttpResponse.ensureSuccess() = assertTrue(status.value in 200..299, "Expected success but found $status")

    private suspend fun start(client: HttpClient): String {
        val response = client.post("/Me/Telegram/Link")
        response.assertStatus(HttpStatusCode.OK)
        val url = response.json().jsonObject.getValue("url").jsonPrimitive.content
        return url.substring(url.indexOf("start=") + "start=".length)
    }

    private suspend fun linked(client: HttpClient): Boolean = client.get("/Me/Telegram").json().jsonObject.getValue("linked").jsonPrimitive.boolean

    private suspend fun linkOf(accountId: UUID): TelegramLink? = factory.db.selectOne(TelegramLinks, "WHERE UserId = ?", accountId)

    private fun lastMessageTo(chat: Long): String = factory.telegram.messages.toList().last { it.chatId == chat }.text

    @Test
    fun `Opening the link in Telegram connects the chat to the account`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)
        val response = client.post("/Me/Telegram/Link")
        val made = response.json().jsonObject
        val url = made.getValue("url").jsonPrimitive.content
        val token = url.substring(url.indexOf("start=") + 6)

        assertTrue(url.startsWith("https://t.me/fbs_test_bot?start="))
        assertTrue(OffsetDateTime.parse(made.getValue("expiresAt").jsonPrimitive.content).toInstant() < Instant.now().plus(Duration.ofMinutes(11)))
        assertFalse(linked(client))
        val stored = linkOf(accountId)!!
        assertNotNull(stored.tokenHash)
        assertNotEquals(token, stored.tokenHash)

        val opened = bot(update("/start $token", chat = 5551))

        assertEquals(HttpStatusCode.OK, opened.status)
        assertTrue(linked(client))
        val link = linkOf(accountId)!!
        assertEquals("5551", link.chatId)
        assertNotNull(link.linkedAt)
        assertNull(link.tokenHash)
        assertTrue(lastMessageTo(5551).contains("Connected to Linker"))
    }

    @Test
    fun `A link works once`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        val token = start(client)
        bot(update("/start $token", chat = 5552)).ensureSuccess()

        // The same link, from this chat and from another
        bot(update("/start $token", chat = 5552)).ensureSuccess()
        bot(update("/start $token", chat = 5553)).ensureSuccess()

        assertTrue(lastMessageTo(5553).contains("expired or has been used"))
        val accountId = factory.accountIdOf(client)
        assertEquals("5552", linkOf(accountId)!!.chatId)
    }

    @Test
    fun `A link that has run out or is made up connects nothing`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)
        val token = start(client)
        factory.db.execute("UPDATE TelegramLink SET TokenExpiresAt = ? WHERE UserId = ?", Instant.now().minusSeconds(5), accountId)

        bot(update("/start $token", chat = 5554)).ensureSuccess()
        bot(update("/start ${"a".repeat(43)}", chat = 5554)).ensureSuccess()
        // Nothing after it
        bot(update("/start   ", chat = 5554)).ensureSuccess()

        assertFalse(linked(client))
        assertEquals(3, factory.telegram.messages.count { it.chatId == 5554L && it.text.contains("expired or has been used") })
        assertFalse(factory.db.exists("SELECT 1 FROM TelegramLink WHERE ChatId = ?", "5554"))
    }

    @Test
    fun `Only a private chat with the bot and the bots secret can connect one`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        val token = start(client)

        val inAGroup = bot(update("/start $token", chat = 5555, chatType = "group"))
        val withoutSecret = bot(update("/start $token", chat = 5556), secret = null)
        val wrongSecret = bot(update("/start $token", chat = 5556), secret = "not-the-secret-0123456789")

        assertEquals(HttpStatusCode.OK, inAGroup.status)
        assertEquals(HttpStatusCode.Unauthorized, withoutSecret.status)
        assertEquals(HttpStatusCode.Unauthorized, wrongSecret.status)
        assertFalse(linked(client))
        // And the link is still good for the private chat
        bot(update("/start $token", chat = 5557)).ensureSuccess()
        assertTrue(linked(client))
    }

    @Test
    fun `A new link replaces one that was not used and leaves the chat that is connected until it is opened`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)
        val first = start(client)
        bot(update("/start $first", chat = 5558)).ensureSuccess()

        val old = start(client)
        val replacement = start(client)
        assertEquals("5558", linkOf(accountId)!!.chatId)
        bot(update("/start $old", chat = 5559)).ensureSuccess()
        assertEquals("5558", linkOf(accountId)!!.chatId)
        bot(update("/start $replacement", chat = 5559)).ensureSuccess()

        assertEquals("5559", linkOf(accountId)!!.chatId)
        assertEquals(1L, factory.db.count("SELECT COUNT(*) FROM TelegramLink WHERE UserId = ?", accountId))
    }

    @Test
    fun `A chat belongs to one account and connecting it to another takes it from the first`() = runBlocking {
        val first = factory.clientFor(ClerkFbsApiFactory.newUserId(), "First")
        val second = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Second")
        bot(update("/start ${start(first)}", chat = 5560)).ensureSuccess()

        bot(update("/start ${start(second)}", chat = 5560)).ensureSuccess()

        assertFalse(linked(first))
        assertTrue(linked(second))
        assertEquals(1L, factory.db.count("SELECT COUNT(*) FROM TelegramLink WHERE ChatId = ?", "5560"))
    }

    @Test
    fun `Disconnecting stops the chat and a link that was made and not used`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        bot(update("/start ${start(client)}", chat = 5561)).ensureSuccess()
        val pending = start(client)

        val response = client.deleteIt("/Me/Telegram")
        bot(update("/start $pending", chat = 5562)).ensureSuccess()

        assertEquals(HttpStatusCode.NoContent, response.status)
        assertFalse(linked(client))
        assertFalse(factory.db.exists("SELECT 1 FROM TelegramLink WHERE ChatId = ?", "5562"))
        // And doing it when nothing is connected is fine
        assertEquals(HttpStatusCode.NoContent, client.delete("/Me/Telegram").status)
    }

    @Test
    fun `Without signing in there is nothing to connect`() = runBlocking {
        val nobody = factory.createClient()

        assertEquals(HttpStatusCode.Unauthorized, nobody.post("/Me/Telegram/Link").status)
        assertEquals(HttpStatusCode.Unauthorized, nobody.get("/Me/Telegram").status)
        assertEquals(HttpStatusCode.Unauthorized, nobody.delete("/Me/Telegram").status)
    }

    @Test
    fun `Whoever starts it at the same moment still has one row and a link that works`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)

        val responses = coroutineScope { (0 until 6).map { async(Dispatchers.Default) { client.post("/Me/Telegram/Link") } }.awaitAll() }

        assertEquals(setOf(HttpStatusCode.OK), responses.map { it.status }.toSet())
        assertEquals(1L, factory.db.count("SELECT COUNT(*) FROM TelegramLink WHERE UserId = ?", accountId))
    }

    @Test
    fun `The bot is asked what it is called once and the configured name is used without asking`() = runBlocking {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId())
        val before = factory.telegram.getMeCalls
        start(client)
        start(client)
        assertTrue(factory.telegram.getMeCalls - before <= 1)

        ClerkFbsApiFactory().use { configured ->
            configured.useSetting("Telegram:BotUsername", "@configured_bot")
            val other = configured.clientFor(ClerkFbsApiFactory.newUserId())
            val url = other.post("/Me/Telegram/Link").json().jsonObject.getValue("url").jsonPrimitive.content

            assertTrue(url.startsWith("https://t.me/configured_bot?start="))
            assertEquals(0, configured.telegram.getMeCalls)
        }
    }

    // What the outbox tells people, in the organisation the factory's API works for
    private suspend fun signedInAsMember(phone: String, chat: String? = null): HttpClient {
        val client = factory.clientFor(ClerkFbsApiFactory.newUserId(), phone)
        val accountId = factory.accountIdOf(client)
        factory.db.execute("UPDATE TenantMember SET UserId = ? WHERE Id = ?", accountId, factory.memberIdOf(phone))
        if (chat != null) {
            factory.db.insert(TelegramLinks, TelegramLink(id = UUID.randomUUID(), userId = accountId, chatId = chat, linkedAt = Instant.now()))
        }

        return client
    }

    private fun book(facility: UUID): String {
        val singapore = ZoneOffset.ofHours(8)
        val day = LocalDate.now(singapore).plusDays(4).atStartOfDay()
        val start = day.plusHours(9).atOffset(singapore)
        val end = day.plusHours(10).atOffset(singapore)
        return """{"conduct":"Lesson","slots":[{"facilityId":"$facility","startDateTime":"$start","endDateTime":"$end"}]}"""
    }

    private suspend fun eiger(): UUID = factory.db.queryOne("SELECT Id FROM Facility WHERE TenantId = ? AND Name = ?", factory.tenantId, "Eiger") { it.uuid(1) }!!

    @Test
    fun `Bookings are told in the chat the account connected and otherwise the one a phone number was linked to`() = runBlocking {
        // The booker has no chat connected to their account, so it is the one their number had. Everyone's has
        // one connected, so that is where it goes rather than to the one their number had
        val booker = signedInAsMember(Users.BOOKER)
        signedInAsMember(Users.ALL_GROUP, chat = "9100")

        val response = booker.postJson("/t/${factory.slug}/Bookings", book(eiger()))

        response.assertStatus(HttpStatusCode.Created)
        // The booker (1001), their unit (1002 has the unit scope), and everyone's, who is in 9100
        val messages = factory.telegram.waitForMessages(3)
        assertEquals(listOf(1001L, 1002L, 9100L), messages.map { it.chatId }.sorted())
    }

    @Test
    fun `Someone in several organisations is told which one a booking is in`() = runBlocking {
        val booker = signedInAsMember(Users.BOOKER)
        val everyone = signedInAsMember(Users.ALL_GROUP, chat = "9101")
        // Also in another organisation
        val other = factory.createOrg()
        val accountId = factory.accountIdOf(everyone)
        factory.db.insert(
            TenantMembers,
            TenantMember(id = UUID.randomUUID(), tenantId = other.tenantId, userId = accountId, displayName = "Elsewhere", status = MemberStatus.Active),
        )

        booker.postJson("/t/${factory.slug}/Bookings", book(eiger())).assertStatus(HttpStatusCode.Created)

        val messages = factory.telegram.waitForMessages(3)
        assertTrue(messages.single { it.chatId == 9101L }.text.startsWith("<b>Test</b>\n"))
        assertFalse(messages.single { it.chatId == 1001L }.text.contains("<b>Test</b>"))
    }

    @Test
    fun `Someone who is waiting to be let in or has left is told nothing`() = runBlocking {
        val booker = signedInAsMember(Users.BOOKER)
        signedInAsMember(Users.ALL_GROUP, chat = "9102")
        factory.db.execute("UPDATE TenantMember SET Status = ? WHERE Id = ?", MemberStatus.Pending, factory.memberIdOf(Users.ALL_GROUP))
        factory.db.execute("UPDATE TenantMember SET Status = ? WHERE Id = ?", MemberStatus.Removed, factory.memberIdOf(Users.SAME_UNIT))

        booker.postJson("/t/${factory.slug}/Bookings", book(eiger())).assertStatus(HttpStatusCode.Created)

        factory.telegram.waitForMessages(1)
        delay(1500)
        assertEquals(listOf(1001L), factory.telegram.messages.map { it.chatId }.sorted())
    }
}
