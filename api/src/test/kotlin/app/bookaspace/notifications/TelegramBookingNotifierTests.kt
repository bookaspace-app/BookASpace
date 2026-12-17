package app.bookaspace.notifications

import app.bookaspace.bookings.BookingService
import app.bookaspace.config.Configuration
import app.bookaspace.data.Database
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.data.entities.OutboxMessage
import app.bookaspace.data.legacy.OutboxMessages
import app.bookaspace.data.entities.OutboxStatus
import app.bookaspace.data.entities.TenantStatus
import app.bookaspace.entities.Booking
import app.bookaspace.json.Payloads
import app.bookaspace.outbox.OutboxDispatcher
import app.bookaspace.outbox.OutboxPermanentFailureException
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxOptions
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.TelegramBotClient
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.FakeTelegram
import app.bookaspace.testing.MetricsRecorder
import app.bookaspace.testing.TestTenant
import io.ktor.client.HttpClient
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * Who is told about a booking change and what they are told, against the database and a fake Telegram,
 * without the API in front.
 */
class TelegramBookingNotifierTests {
    private val bookerPhone = "6591000001"
    private val colleaguePhone = "6591000002"

    private val singapore = ZoneOffset.ofHours(8)

    private fun at(hours: Double, days: Long = 10): OffsetDateTime {
        val today = LocalDate.now(singapore)
        return today.atStartOfDay().atOffset(singapore).plusDays(days).plusMinutes((hours * 60).toLong())
    }

    private fun newBooking(facility: String, from: Double, to: Double, days: Long = 10) =
        Booking(
            facilityName = facility,
            startDateTime = at(from, days),
            endDateTime = at(to, days),
            conduct = "Section training",
            description = "Bring water",
            pocName = "SGT Poc",
            pocPhone = "6598765432",
            userPhone = bookerPhone,
        )

    private val clients = mutableListOf<Database>()
    private val http = mutableListOf<HttpClient>()

    @AfterTest
    fun close() {
        clients.forEach { it.close() }
        http.forEach { it.close() }
    }

    private inner class Setup(val tenant: TestTenant, val telegram: FakeTelegram) {
        lateinit var booker: UUID
        lateinit var colleague: UUID

        private var made: BookingService? = null

        /** Made when first used, as it is the LegacyBookings slice's (see [BookingServices]). */
        suspend fun service(): BookingService = made ?: BookingServices.forTenant(tenant, tenant.newClient().also { clients += it }).also { made = it }

        fun notifier(configuration: Configuration = Configuration.of(), metrics: BookASpaceMetrics = BookASpaceMetrics.noop()): TelegramBookingNotifier {
            val client = HttpClient(telegram.engine).also { http += it }
            return TelegramBookingNotifier(tenant.db, TelegramBotClient("123456:test-token", client), TelegramThrottle(configuration), metrics)
        }

        suspend fun create(vararg bookings: Booking) = service().create(bookings.toList())

        suspend fun messages(): List<OutboxMessage> = tenant.db.select(OutboxMessages, "WHERE TenantId = ? ORDER BY CreatedAt", tenant.tenantId)

        suspend fun handle(message: OutboxMessage, metrics: BookASpaceMetrics = BookASpaceMetrics.noop()) = notifier(metrics = metrics).handle(message.toHandled())
    }

    private suspend fun setUp(): Setup {
        val tenant = TestTenant.create()
        val alpha = tenant.addTeam("Alpha")
        val bravo = tenant.addTeam("Bravo")
        val charlie = tenant.addTeam("Charlie")
        val setup = Setup(tenant, FakeTelegram())
        setup.booker = tenant.addMember("CPT Booker", "+$bookerPhone", alpha, telegramChatId = "1001", scope = NotificationScope.None)
        setup.colleague = tenant.addMember("LTA Colleague", "+$colleaguePhone", alpha, telegramChatId = "1002", scope = NotificationScope.Team)
        tenant.addMember("3SG Everyone", "+6591000003", bravo, telegramChatId = "1003", scope = NotificationScope.All)
        tenant.addMember("PTE Other Unit", "+6591000004", bravo, telegramChatId = "1004", scope = NotificationScope.Team)
        tenant.addMember("MAJ Not Interested", "+6591000005", charlie, telegramChatId = "1005", scope = NotificationScope.None)
        tenant.addMember("PTE No Telegram", "+6591000006", alpha, scope = NotificationScope.Team)
        tenant.addMember("PTE Left", "+6591000007", alpha, status = MemberStatus.Removed, telegramChatId = "1006", scope = NotificationScope.All)
        tenant.addFacility("Eiger", all = true)
        tenant.addFacility("Field", all = true)
        return setup
    }

    private fun chats(telegram: FakeTelegram): List<Long> = telegram.messages.map { it.chatId }.sorted()

    @Test
    fun `The booker their unit and everyone who asked to hear are told and nobody else`() = runBlocking {
        val setup = setUp()
        setup.create(newBooking("Field", 8.0, 10.0))

        setup.handle(setup.messages().single())

        // The booker (who asked for nothing), the unit's, the "All" one. Not another unit, not "None", not
        // someone with no Telegram, not someone who has left
        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
        val text = setup.telegram.messages.first().text
        assertTrue(text.contains("CREATED"))
        assertTrue(text.contains("Field"))
        assertTrue(text.contains("Booked by: Alpha / CPT Booker, 6591000001"))
        assertTrue(text.contains("POC: SGT Poc, 6598765432"))
    }

    @Test
    fun `Times are in the tenants time zone rather than the servers`() = runBlocking {
        val setup = setUp()
        setup.create(newBooking("Field", 8.0, 10.0))

        setup.handle(setup.messages().single())

        val text = setup.telegram.messages.first().text
        assertTrue(text.contains(" 08:00 – ") && text.contains(" 10:00\n"))
    }

    @Test
    fun `Someone with no telegram who made the booking does not stop the others hearing`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        booking.userPhone = "6591000006"
        setup.create(booking)

        setup.handle(setup.messages().single())

        // Their unit and the "All" one; there was nobody to tell in the booker's own chat
        assertEquals(listOf(1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `Someone who has blocked the bot is skipped and the others are still told`() = runBlocking {
        val setup = setUp()
        setup.telegram.blockedChatIds.add(1002)
        setup.create(newBooking("Field", 8.0, 10.0))

        setup.handle(setup.messages().single())

        assertEquals(listOf(1001L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `A failure is tried again without telling twice the people who were told`() = runBlocking {
        val setup = setUp()
        setup.telegram.failingChatIds.add(1003)
        setup.create(newBooking("Field", 8.0, 10.0))
        val message = setup.messages().single()

        assertFailsWith<Exception> { setup.handle(message) }

        assertEquals(listOf(1001L, 1002L), chats(setup.telegram))
        val saved = Payloads.decode<TelegramBookingPayload>(setup.messages().single().payload)
        assertEquals(2, saved.delivered.size)

        setup.telegram.failingChatIds.clear()
        setup.handle(setup.messages().single())

        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `An update says where it was and who changed it`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.create(booking)
        val move = newBooking("Field", 12.0, 14.0)
        move.id = booking.id

        setup.service().update(move, colleaguePhone, checkForClash = true)
        setup.handle(setup.messages()[1])

        val text = setup.telegram.messages.first().text
        assertTrue(text.contains("UPDATED"))
        assertTrue(text.contains("Was: ") && text.contains(" 08:00 – ") && text.contains(" 10:00"))
        assertTrue(text.contains("Updated by: Alpha / LTA Colleague, 6591000002"))
        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `A change that does not move it has no was`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.create(booking)
        val rename = newBooking("Field", 8.0, 10.0)
        rename.id = booking.id
        rename.conduct = "Renamed"

        setup.service().update(rename, bookerPhone, checkForClash = false)
        setup.handle(setup.messages()[1])

        assertFalse(setup.telegram.messages.first().text.contains("Was:"))
    }

    @Test
    fun `A cancellation says who cancelled it`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.create(booking)

        setup.service().delete(booking.id, colleaguePhone)
        setup.handle(setup.messages()[1])

        val text = setup.telegram.messages.first().text
        assertTrue(text.contains("CANCELLED"))
        assertTrue(text.contains("Cancelled by: Alpha / LTA Colleague, 6591000002"))
    }

    @Test
    fun `Bookings made together are one message for each person`() = runBlocking {
        val setup = setUp()
        setup.create(newBooking("Field", 8.0, 10.0, days = 10), newBooking("Eiger", 8.0, 10.0, days = 11), newBooking("Field", 8.0, 10.0, days = 12))

        setup.handle(setup.messages().single())

        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
        assertTrue(setup.telegram.messages.first().text.contains("3 bookings"))
    }

    @Test
    fun `A message about bookings that do not exist cannot be helped by trying again`() = runBlocking {
        val setup = setUp()
        val message =
            OutboxMessage(
                id = UUID.randomUUID(),
                tenantId = setup.tenant.tenantId,
                type = TelegramBookingNotifier.MESSAGE_TYPE,
                payload = Payloads.encode(TelegramBookingPayload(bookingIds = listOf(UUID.randomUUID()))),
            )

        assertFailsWith<OutboxPermanentFailureException> { setup.handle(message) }
        Unit
    }

    @Test
    fun `A message that makes no sense cannot be helped by trying again`() = runBlocking {
        val setup = setUp()
        val message =
            OutboxMessage(
                id = UUID.randomUUID(),
                tenantId = setup.tenant.tenantId,
                type = TelegramBookingNotifier.MESSAGE_TYPE,
                payload = "{not json",
            )

        assertFailsWith<OutboxPermanentFailureException> { setup.handle(message) }
        Unit
    }

    @Test
    fun `Sending is kept to a number of messages a second`() = runBlocking {
        val throttle = TelegramThrottle(Configuration.of("Telegram:MessagesPerSecond" to "10"))

        val start = System.nanoTime()
        repeat(30) { throttle.await() }
        val elapsed = Duration.ofNanos(System.nanoTime() - start)

        // 10 at once, then 10 a second: two more seconds for the other 20
        assertTrue(elapsed >= Duration.ofMillis(1500) && elapsed <= Duration.ofSeconds(6), "Took $elapsed")
    }

    private suspend fun dispatcherFor(setup: Setup, metrics: BookASpaceMetrics = BookASpaceMetrics.noop()) =
        OutboxDispatcher(
            setup.tenant.newClient().also { clients += it },
            listOf(setup.notifier()),
            OutboxSignal(),
            OutboxOptions(tenantId = setup.tenant.tenantId),
            metrics,
        )

    private suspend fun setStatus(setup: Setup, status: TenantStatus) {
        setup.tenant.db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", status, setup.tenant.tenantId)
    }

    @ParameterizedTest
    @EnumSource(value = TenantStatus::class, names = ["Suspended", "PendingDeletion"])
    fun `Nobody is told about an organisation that cannot be used and what was not sent is not sent later`(status: TenantStatus) = runBlocking {
        val setup = setUp()
        setup.create(newBooking("Field", 8.0, 10.0))
        val message = setup.messages().single()
        setStatus(setup, status)
        val dispatcher = dispatcherFor(setup)

        dispatcher.processDue()

        assertTrue(setup.telegram.messages.isEmpty())
        assertEquals(OutboxStatus.Skipped, setup.messages().single { it.id == message.id }.status)

        // Made active again it is not sent, as it is about what happened then, and what happens next is
        setStatus(setup, TenantStatus.Active)
        dispatcher.processDue()
        assertTrue(setup.telegram.messages.isEmpty())
        setup.create(newBooking("Eiger", 8.0, 10.0))
        dispatcher.processDue()
        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `A message taken just before the organisation was suspended tells nobody either`() = runBlocking {
        val setup = setUp()
        setup.create(newBooking("Field", 8.0, 10.0))
        setStatus(setup, TenantStatus.Suspended)

        // Handled directly, as if the dispatcher had taken it a moment before
        setup.handle(setup.messages().single())

        assertTrue(setup.telegram.messages.isEmpty())
    }

    @Test
    fun `Each person told is counted by whether it got to them and how long telegram took is timed`() = runBlocking {
        val setup = setUp()
        setup.telegram.blockedChatIds.add(1002)
        setup.telegram.failingChatIds.add(1003)
        setup.create(newBooking("Field", 8.0, 10.0))
        MetricsRecorder().use { metrics ->
            assertFailsWith<Exception> { setup.handle(setup.messages().single(), metrics.metrics) }

            assertEquals(1.0, metrics.sum("bookaspace.telegram.messages", "result" to "sent"))
            assertEquals(1.0, metrics.sum("bookaspace.telegram.messages", "result" to "blocked"))
            assertEquals(1.0, metrics.sum("bookaspace.telegram.messages", "result" to "failed"))
            // Each time Telegram was asked, however it went
            assertEquals(3L, metrics.recorded("bookaspace.telegram.send.duration"))

            // Tried again, those who were told are not told, or counted, again
            setup.telegram.failingChatIds.clear()
            setup.handle(setup.messages().single(), metrics.metrics)
            assertEquals(2.0, metrics.sum("bookaspace.telegram.messages", "result" to "sent"))
            assertEquals(4.0, metrics.sum("bookaspace.telegram.messages"))
        }
    }

    @Test
    fun `Nobody told is nothing counted for an organisation that cannot be used`() = runBlocking {
        val setup = setUp()
        setup.create(newBooking("Field", 8.0, 10.0))
        setStatus(setup, TenantStatus.Suspended)
        MetricsRecorder().use { metrics ->
            setup.handle(setup.messages().single(), metrics.metrics)

            assertEquals(0.0, metrics.sum("bookaspace.telegram.messages"))
            assertEquals(0L, metrics.recorded("bookaspace.telegram.send.duration"))
        }
    }
}
