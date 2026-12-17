package app.bookaspace.endpoints

import app.bookaspace.bookings.Booking
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.testing.BotUpdates
import app.bookaspace.testing.BotUpdates.postToBot
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.ApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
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
    private val factory = ClerkApiFactory()

    @AfterTest
    fun close() = factory.close()

    private fun update(text: String, chat: Long = 5551, chatType: String = "private"): JsonObject = BotUpdates.text(text, chat, chatType)

    private suspend fun bot(update: JsonObject, secret: String? = ApiFactory.TELEGRAM_WEBHOOK_SECRET): HttpResponse = factory.postToBot(update, secret)

    private fun HttpResponse.ensureSuccess() = assertTrue(status.value in 200..299, "Expected success but found $status")

    private suspend fun start(client: HttpClient): String {
        val response = client.post("/Me/Telegram/Link")
        response.assertStatus(HttpStatusCode.OK)
        val url = response.json().jsonObject.getValue("url").jsonPrimitive.content
        return url.substring(url.indexOf("start=") + "start=".length)
    }

    private suspend fun linked(client: HttpClient): Boolean = client.get("/Me/Telegram").json().jsonObject.getValue("linked").jsonPrimitive.boolean

    private suspend fun linkOf(accountId: UUID): TelegramLink? = factory.repos.telegram.findByAccount(accountId)

    private suspend fun pendingTokenOf(accountId: UUID) = factory.repos.telegram.tokenOf(accountId)

    private fun lastMessageTo(chat: Long): String = factory.telegram.messages.toList().last { it.chatId == chat }.text

    @Test
    fun `Opening the link in Telegram connects the chat to the account`() = runBlocking {
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)
        val response = client.post("/Me/Telegram/Link")
        val made = response.json().jsonObject
        val url = made.getValue("url").jsonPrimitive.content
        val token = url.substring(url.indexOf("start=") + 6)

        assertTrue(url.startsWith("https://t.me/bookaspace_test_bot?start="))
        assertTrue(OffsetDateTime.parse(made.getValue("expiresAt").jsonPrimitive.content).toInstant() < Instant.now().plus(Duration.ofMinutes(11)))
        assertFalse(linked(client))
        assertNull(linkOf(accountId))
        assertNotEquals(token, pendingTokenOf(accountId)!!.tokenHash)

        val opened = bot(update("/start $token", chat = 5551))

        assertEquals(HttpStatusCode.OK, opened.status)
        assertTrue(linked(client))
        val link = linkOf(accountId)!!
        assertEquals("5551", link.chatId)
        assertNotNull(link.linkedAt)
        assertNull(pendingTokenOf(accountId))
        assertTrue(lastMessageTo(5551).contains("Connected to Linker"))
    }

    @Test
    fun `A link works once`() = runBlocking {
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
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
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)
        val token = start(client)
        factory.repos.telegram.saveToken(pendingTokenOf(accountId)!!.copy(expiresAt = Instant.now().minusSeconds(5)))

        bot(update("/start $token", chat = 5554)).ensureSuccess()
        bot(update("/start ${"a".repeat(43)}", chat = 5554)).ensureSuccess()
        // Nothing after it
        bot(update("/start   ", chat = 5554)).ensureSuccess()

        assertFalse(linked(client))
        assertEquals(3, factory.telegram.messages.count { it.chatId == 5554L && it.text.contains("expired or has been used") })
        assertNull(factory.repos.telegram.findByChat("5554"))
    }

    @Test
    fun `Only a private chat with the bot and the bots secret can connect one`() = runBlocking {
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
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
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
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
        assertNull(pendingTokenOf(accountId))
    }

    @Test
    fun `A chat belongs to one account and connecting it to another takes it from the first`() = runBlocking {
        val first = factory.clientFor(ClerkApiFactory.newUserId(), "First")
        val second = factory.clientFor(ClerkApiFactory.newUserId(), "Second")
        bot(update("/start ${start(first)}", chat = 5560)).ensureSuccess()

        bot(update("/start ${start(second)}", chat = 5560)).ensureSuccess()

        assertFalse(linked(first))
        assertTrue(linked(second))
        assertEquals(factory.accountIdOf(second), factory.repos.telegram.findByChat("5560")!!.accountId)
    }

    @Test
    fun `Disconnecting stops the chat and a link that was made and not used`() = runBlocking {
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
        bot(update("/start ${start(client)}", chat = 5561)).ensureSuccess()
        val pending = start(client)

        val response = client.deleteIt("/Me/Telegram")
        bot(update("/start $pending", chat = 5562)).ensureSuccess()

        assertEquals(HttpStatusCode.NoContent, response.status)
        assertFalse(linked(client))
        assertNull(factory.repos.telegram.findByChat("5562"))
        assertNull(pendingTokenOf(factory.accountIdOf(client)))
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
        val client = factory.clientFor(ClerkApiFactory.newUserId(), "Linker")
        val accountId = factory.accountIdOf(client)

        val responses = coroutineScope { (0 until 6).map { async(Dispatchers.Default) { client.post("/Me/Telegram/Link") } }.awaitAll() }

        assertEquals(setOf(HttpStatusCode.OK), responses.map { it.status }.toSet())
        assertNotNull(pendingTokenOf(accountId))
    }

    @Test
    fun `The bot is asked what it is called once and the configured name is used without asking`() = runBlocking {
        val client = factory.clientFor(ClerkApiFactory.newUserId())
        val before = factory.telegram.getMeCalls
        start(client)
        start(client)
        assertTrue(factory.telegram.getMeCalls - before <= 1)

        ClerkApiFactory().use { configured ->
            configured.useSetting("Telegram:BotUsername", "@configured_bot")
            val other = configured.clientFor(ClerkApiFactory.newUserId())
            val url = other.post("/Me/Telegram/Link").json().jsonObject.getValue("url").jsonPrimitive.content

            assertTrue(url.startsWith("https://t.me/configured_bot?start="))
            assertEquals(0, configured.telegram.getMeCalls)
        }
    }

    // What the outbox tells people, in the organisation the factory's API works for
    private suspend fun signedInAsMember(phone: String, chat: String? = null): HttpClient {
        val client = factory.clientFor(ClerkApiFactory.newUserId(), phone)
        val accountId = factory.accountIdOf(client)
        factory.repos.members.save(factory.repos.members.find(factory.memberIdOf(phone))!!.copy(accountId = accountId))
        if (chat != null) {
            factory.repos.telegram.save(TelegramLink(accountId, chat))
        }

        return client
    }

    /** A booking of the booker's, and the outbox message that says so, as the booking endpoint writes them. */
    private suspend fun book() {
        val singapore = ZoneOffset.ofHours(8)
        val start = LocalDate.now(singapore).plusDays(4).atStartOfDay().plusHours(9).atOffset(singapore).toInstant()
        val booker = factory.memberIdOf(Users.BOOKER)
        val booking =
            Booking(
                id = UUID.randomUUID(),
                tenantId = factory.tenantId,
                facilityId = factory.repos.facilities.findByName(factory.tenantId, "Eiger")!!.id,
                startsAt = start,
                endsAt = start.plusSeconds(3600),
                title = "Lesson",
                bookedByMemberId = booker,
            )
        factory.repos.bookings.insert(booking)
        OutboxWriter(factory.db).enqueue(
            factory.tenantId,
            TelegramBookingPayload.TYPE,
            TelegramBookingPayload(change = BookingChange.Created, bookingIds = listOf(booking.id), actorMemberId = booker),
        )
    }

    @Test
    fun `Bookings are told in the chat the account connected and otherwise the one a phone number was linked to`() = runBlocking {
        // The booker has no chat connected to their account, so it is the one their number had. Everyone's has
        // one connected, so that is where it goes rather than to the one their number had
        signedInAsMember(Users.BOOKER)
        signedInAsMember(Users.ALL_GROUP, chat = "9100")

        book()

        // The booker (1001), their team (1002 has the team scope), and everyone's, who is in 9100
        val messages = factory.telegram.waitForMessages(3)
        assertEquals(listOf(1001L, 1002L, 9100L), messages.map { it.chatId }.sorted())
    }

    @Test
    fun `Someone in several organisations is told which one a booking is in`() = runBlocking {
        signedInAsMember(Users.BOOKER)
        val everyone = signedInAsMember(Users.ALL_GROUP, chat = "9101")
        // Also in another organisation
        val other = factory.createOrg()
        val accountId = factory.accountIdOf(everyone)
        factory.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = other.tenantId, accountId = accountId, displayName = "Elsewhere", status = MemberStatus.Active))

        book()

        val messages = factory.telegram.waitForMessages(3)
        assertTrue(messages.single { it.chatId == 9101L }.text.startsWith("<b>Test</b>\n"))
        assertFalse(messages.single { it.chatId == 1001L }.text.contains("<b>Test</b>"))
    }

    @Test
    fun `Someone who is waiting to be let in or has left is told nothing`() = runBlocking {
        signedInAsMember(Users.BOOKER)
        signedInAsMember(Users.ALL_GROUP, chat = "9102")
        for ((phone, status) in listOf(Users.ALL_GROUP to MemberStatus.Pending, Users.SAME_UNIT to MemberStatus.Removed)) {
            factory.repos.members.save(factory.repos.members.find(factory.memberIdOf(phone))!!.copy(status = status))
        }

        book()

        factory.telegram.waitForMessages(1)
        delay(1500)
        assertEquals(listOf(1001L), factory.telegram.messages.map { it.chatId }.sorted())
    }
}
