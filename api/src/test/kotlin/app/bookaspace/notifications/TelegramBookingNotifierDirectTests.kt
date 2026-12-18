package app.bookaspace.notifications

import app.bookaspace.accounts.Account
import app.bookaspace.bookings.Booking
import app.bookaspace.config.Configuration
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.json.Payloads
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.TelegramBotClient
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.FakeTelegram
import app.bookaspace.testing.TestTenant
import io.ktor.client.HttpClient
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The same notifier as [TelegramBookingNotifierTests], with the bookings and their outbox messages written straight to the tables rather than by
 * the booking service, so that what is the notifier's own (who is told, in which chat, and what, with what is kept when sending fails) is covered
 * without the booking service: these are not C# tests.
 */
class TelegramBookingNotifierDirectTests {
    private class Fixture(val tenant: TestTenant, val telegram: FakeTelegram, val booker: UUID, val facility: UUID) {
        val http = HttpClient(telegram.engine)

        fun notifier() = TelegramBookingNotifier(tenant.repos, TelegramBotClient("123456:test-token", http), TelegramThrottle(Configuration.of()), BookASpaceMetrics.noop())
    }

    private suspend fun setUp(): Fixture {
        val tenant = TestTenant.create()
        val design = tenant.addTeam("Design")
        val support = tenant.addTeam("Support")
        val booker = tenant.addMember("Sam Lee", "+6591000001", design, telegramChatId = "1001")
        tenant.addMember("Jo Park", "+6591000002", design, telegramChatId = "1002", scope = NotificationScope.Team)
        tenant.addMember("Pat Everyone", "+6591000003", support, telegramChatId = "1003", scope = NotificationScope.All)
        tenant.addMember("Kim Other Team", "+6591000004", support, telegramChatId = "1004", scope = NotificationScope.Team)
        tenant.addMember("Max No Telegram", "+6591000006", design, scope = NotificationScope.Team)
        tenant.addMember("Ray Left", "+6591000007", design, status = MemberStatus.Removed, telegramChatId = "1006", scope = NotificationScope.All)
        val facility = tenant.addFacility("Field", all = true)
        return Fixture(tenant, FakeTelegram(), booker, facility)
    }

    private suspend fun book(f: Fixture, change: BookingChange = BookingChange.Created, previous: Boolean = false, withMember: UUID? = null): OutboxMessage {
        val id = UUID.randomUUID()
        val start = Instant.parse("2026-10-03T00:00:00Z")
        f.tenant.repos.bookings.insert(
            Booking(
                id = id,
                tenantId = f.tenant.tenantId,
                facilityId = f.facility,
                startsAt = start,
                endsAt = start.plusSeconds(7200),
                title = "Team <workshop>",
                description = "Bring water",
                contactName = "Riley Chan",
                contactPhone = "6598765432",
                bookedByMemberId = f.booker,
            ),
        )
        val payload =
            TelegramBookingPayload(
                change = change,
                bookingIds = listOf(id),
                actorMemberId = withMember ?: f.booker,
                previousStartUtc = if (previous) start.minusSeconds(3600) else null,
                previousEndUtc = if (previous) start else null,
            )
        val messageId = OutboxWriter(f.tenant.repos).enqueue(f.tenant.tenantId, TelegramBookingPayload.TYPE, payload)
        return f.tenant.repos.outbox.find(messageId)!!
    }

    private fun chats(f: Fixture) = f.telegram.messages.map { it.chatId }.sorted()

    @Test
    fun `The booker their team and everyone who asked to hear are told in the tenants time zone`() = runBlocking {
        val f = setUp()

        f.notifier().handle(book(f, previous = true))

        assertEquals(listOf(1001L, 1002L, 1003L), chats(f))
        val text = f.telegram.messages.first().text
        assertEquals(
            "<b>CREATED</b> · <b>Field</b> (Group)\nTeam &lt;workshop&gt;\nSaturday, 03 October 2026 08:00 – Saturday, 03 October 2026 10:00\n" +
                "Was: Saturday, 03 October 2026 07:00 – Saturday, 03 October 2026 08:00\nContact: Riley Chan, 6598765432\nBooked by: Design / Sam Lee, 6591000001\nBring water\nRef: ",
            text.substringBefore("Ref: ") + "Ref: ",
        )
    }

    @Test
    fun `Someone told in an account chat is told there and in several organisations which one`() = runBlocking {
        val f = setUp()
        // Not one that another test connects: a chat is one account's, in the whole database
        val chat = 8_000_000_000L + java.util.concurrent.ThreadLocalRandom.current().nextLong(1_000_000_000L)
        val everyone = f.tenant.repos.members.ofTenant(f.tenant.tenantId).single { it.displayName == "Pat Everyone" }
        val accountId = UUID.randomUUID()
        f.tenant.repos.accounts.insert(Account(id = accountId, clerkUserId = "user_$accountId", name = "X"))
        f.tenant.repos.members.save(everyone.copy(accountId = accountId))
        f.tenant.repos.telegram.save(TelegramLink(accountId, chat.toString()))
        val other = TestTenant.create()
        other.repos.members.insert(Member(id = UUID.randomUUID(), tenantId = other.tenantId, accountId = accountId, displayName = "Elsewhere"))

        f.notifier().handle(book(f))

        assertEquals(listOf(1001L, 1002L, chat).sorted(), chats(f))
        assertTrue(f.telegram.messages.single { it.chatId == chat }.text.startsWith("<b>Test</b>\n"))
        assertTrue(!f.telegram.messages.single { it.chatId == 1001L }.text.contains("<b>Test</b>"))
    }

    @Test
    fun `What was delivered is kept when sending fails part way`() = runBlocking {
        val f = setUp()
        f.telegram.failingChatIds.add(1003)
        val message = book(f)

        assertFailsWith<Exception> { f.notifier().handle(message) }

        assertEquals(listOf(1001L, 1002L), chats(f))
        val saved = Payloads.decode<TelegramBookingPayload>(f.tenant.repos.outbox.find(message.id)!!.payloadText)
        assertEquals(2, saved.delivered.size)

        f.telegram.failingChatIds.clear()
        f.notifier().handle(f.tenant.repos.outbox.find(message.id)!!)

        assertEquals(listOf(1001L, 1002L, 1003L), chats(f))
    }
}
