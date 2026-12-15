package app.bookaspace.fbs.notifications

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.entities.OutboxMessages
import app.bookaspace.fbs.data.entities.TelegramLink
import app.bookaspace.fbs.data.entities.TelegramLinks
import app.bookaspace.fbs.data.entities.Booking as DataBooking
import app.bookaspace.fbs.json.Payloads
import app.bookaspace.fbs.outbox.BookingChange
import app.bookaspace.fbs.outbox.OutboxWriter
import app.bookaspace.fbs.outbox.TelegramBookingPayload
import app.bookaspace.fbs.telegram.TelegramBotClient
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.testing.FakeTelegram
import app.bookaspace.fbs.testing.TestTenant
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
 * without the LegacyBookings slice: these are not C# tests.
 */
class TelegramBookingNotifierDirectTests {
    private class Fixture(val tenant: TestTenant, val telegram: FakeTelegram, val booker: UUID, val facility: UUID) {
        val http = HttpClient(telegram.engine)

        fun notifier() = TelegramBookingNotifier(tenant.db, TelegramBotClient("123456:test-token", http), TelegramThrottle(Configuration.of()), FbsMetrics.noop())
    }

    private suspend fun setUp(): Fixture {
        val tenant = TestTenant.create()
        val alpha = tenant.addUnit("Alpha")
        val bravo = tenant.addUnit("Bravo")
        val booker = tenant.addMember("CPT Booker", "+6591000001", alpha, telegramChatId = "1001")
        tenant.addMember("LTA Colleague", "+6591000002", alpha, telegramChatId = "1002", scope = NotificationScope.Unit)
        tenant.addMember("3SG Everyone", "+6591000003", bravo, telegramChatId = "1003", scope = NotificationScope.All)
        tenant.addMember("PTE Other Unit", "+6591000004", bravo, telegramChatId = "1004", scope = NotificationScope.Unit)
        tenant.addMember("PTE No Telegram", "+6591000006", alpha, scope = NotificationScope.Unit)
        tenant.addMember("PTE Left", "+6591000007", alpha, status = MemberStatus.Removed, telegramChatId = "1006", scope = NotificationScope.All)
        val facility = tenant.addFacility("Field", all = true)
        return Fixture(tenant, FakeTelegram(), booker, facility)
    }

    private suspend fun book(f: Fixture, change: BookingChange = BookingChange.Created, previous: Boolean = false, withMember: UUID? = null): OutboxMessage {
        val id = UUID.randomUUID()
        val start = Instant.parse("2026-10-03T00:00:00Z")
        f.tenant.db.insert(
            Bookings,
            DataBooking(
                id = id,
                tenantId = f.tenant.tenantId,
                facilityId = f.facility,
                startUtc = start,
                endUtc = start.plusSeconds(7200),
                conduct = "Section <training>",
                description = "Bring water",
                pocName = "SGT Poc",
                pocPhone = "6598765432",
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
        val messageId = OutboxWriter(f.tenant.db).enqueue(f.tenant.tenantId, TelegramBookingPayload.TYPE, payload)
        return f.tenant.db.selectOne(OutboxMessages, "WHERE Id = ?", messageId)!!
    }

    private fun chats(f: Fixture) = f.telegram.messages.map { it.chatId }.sorted()

    @Test
    fun `The booker their unit and everyone who asked to hear are told in the tenants time zone`() = runBlocking {
        val f = setUp()

        f.notifier().handle(book(f, previous = true))

        assertEquals(listOf(1001L, 1002L, 1003L), chats(f))
        val text = f.telegram.messages.first().text
        assertEquals(
            "<b>CREATED</b> · <b>Field</b> (Group)\nSection &lt;training&gt;\nSaturday, 03 October 2026 08:00 – Saturday, 03 October 2026 10:00\n" +
                "Was: Saturday, 03 October 2026 07:00 – Saturday, 03 October 2026 08:00\nPOC: SGT Poc, 6598765432\nBooked by: Alpha / CPT Booker, 6591000001\nBring water\nRef: ",
            text.substringBefore("Ref: ") + "Ref: ",
        )
    }

    @Test
    fun `Someone told in an account chat is told there and in several organisations which one`() = runBlocking {
        val f = setUp()
        // Not one that another test connects: a chat is one account's, in the whole database
        val chat = 8_000_000_000L + java.util.concurrent.ThreadLocalRandom.current().nextLong(1_000_000_000L)
        val everyone = f.tenant.db.select(app.bookaspace.fbs.data.entities.TenantMembers, "WHERE TenantId = ? AND DisplayName = ?", f.tenant.tenantId, "3SG Everyone").single()
        val accountId = UUID.randomUUID()
        f.tenant.db.insert(app.bookaspace.fbs.data.entities.UserAccounts, app.bookaspace.fbs.data.entities.UserAccount(id = accountId, clerkUserId = "user_$accountId", name = "X", email = null))
        f.tenant.db.execute("UPDATE TenantMember SET UserId = ? WHERE Id = ?", accountId, everyone.id)
        f.tenant.db.insert(TelegramLinks, TelegramLink(id = UUID.randomUUID(), userId = accountId, chatId = chat.toString(), linkedAt = Instant.now()))
        val other = TestTenant.create()
        other.db.insert(
            app.bookaspace.fbs.data.entities.TenantMembers,
            app.bookaspace.fbs.data.entities.TenantMember(id = UUID.randomUUID(), tenantId = other.tenantId, userId = accountId, displayName = "Elsewhere"),
        )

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
        val saved = Payloads.decode<TelegramBookingPayload>(f.tenant.db.selectOne(OutboxMessages, "WHERE Id = ?", message.id)!!.payload)
        assertEquals(2, saved.delivered.size)

        f.telegram.failingChatIds.clear()
        f.notifier().handle(f.tenant.db.selectOne(OutboxMessages, "WHERE Id = ?", message.id)!!)

        assertEquals(listOf(1001L, 1002L, 1003L), chats(f))
    }
}
