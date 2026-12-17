package app.bookaspace.notifications

import app.bookaspace.bookings.Booking
import app.bookaspace.config.Configuration
import app.bookaspace.data.Database
import app.bookaspace.json.Payloads
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.OutboxDispatcher
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxOptions
import app.bookaspace.outbox.OutboxPermanentFailureException
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.TelegramBotClient
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.testing.FakeTelegram
import app.bookaspace.testing.MetricsRecorder
import app.bookaspace.testing.TestTenant
import io.ktor.client.HttpClient
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * Who is told about a booking change and what they are told, against the database and a fake Telegram,
 * without the API in front. The bookings and the outbox messages are written the way the booking endpoints write them.
 */
class TelegramBookingNotifierTests {
    private val singapore = ZoneOffset.ofHours(8)

    private fun at(hours: Double, days: Long = 10): Instant {
        val today = LocalDate.now(singapore)
        return today.atStartOfDay().atOffset(singapore).plusDays(days).plusMinutes((hours * 60).toLong()).toInstant()
    }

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
        lateinit var noTelegram: UUID
        lateinit var field: UUID
        lateinit var eiger: UUID

        fun notifier(configuration: Configuration = Configuration.of(), metrics: BookASpaceMetrics = BookASpaceMetrics.noop()): TelegramBookingNotifier {
            val client = HttpClient(telegram.engine).also { http += it }
            return TelegramBookingNotifier(tenant.repos, TelegramBotClient("123456:test-token", client), TelegramThrottle(configuration), metrics)
        }

        /** Books the facility and says so in the outbox, as the booking endpoints do. */
        suspend fun book(facility: UUID, from: Double, to: Double, days: Long = 10, by: UUID = booker): UUID =
            insert(facility, from, to, days, by).also { tell(BookingChange.Created, listOf(it), by) }

        suspend fun insert(facility: UUID, from: Double, to: Double, days: Long = 10, by: UUID = booker, batch: UUID? = null): UUID {
            val id = UUID.randomUUID()
            tenant.repos.bookings.insert(
                Booking(
                    id = id,
                    tenantId = tenant.tenantId,
                    facilityId = facility,
                    startsAt = at(from, days),
                    endsAt = at(to, days),
                    title = "Team workshop",
                    description = "Bring water",
                    contactName = "Riley Chan",
                    contactPhone = "6598765432",
                    bookedByMemberId = by,
                    batchId = batch,
                ),
            )
            return id
        }

        suspend fun tell(change: BookingChange, ids: List<UUID>, actor: UUID, previous: Pair<Instant, Instant>? = null) {
            OutboxWriter(tenant.db).enqueue(
                tenant.tenantId,
                TelegramBookingPayload.TYPE,
                TelegramBookingPayload(change = change, bookingIds = ids, actorMemberId = actor, previousStartUtc = previous?.first, previousEndUtc = previous?.second),
            )
        }

        suspend fun messages(): List<OutboxMessage> = tenant.repos.outbox.forTenant(tenant.tenantId)

        suspend fun handle(message: OutboxMessage, metrics: BookASpaceMetrics = BookASpaceMetrics.noop()) = notifier(metrics = metrics).handle(message)

        suspend fun setStatus(status: TenantStatus) {
            tenant.repos.tenants.save(tenant.repos.tenants.find(tenant.tenantId)!!.copy(status = status))
        }
    }

    private suspend fun setUp(): Setup {
        val tenant = TestTenant.create()
        val design = tenant.addTeam("Design")
        val support = tenant.addTeam("Support")
        val finance = tenant.addTeam("Finance")
        val setup = Setup(tenant, FakeTelegram())
        setup.booker = tenant.addMember("Sam Lee", "+6591000001", design, telegramChatId = "1001", scope = NotificationScope.None)
        setup.colleague = tenant.addMember("Jo Park", "+6591000002", design, telegramChatId = "1002", scope = NotificationScope.Team)
        tenant.addMember("Pat Everyone", "+6591000003", support, telegramChatId = "1003", scope = NotificationScope.All)
        tenant.addMember("Kim Other Team", "+6591000004", support, telegramChatId = "1004", scope = NotificationScope.Team)
        tenant.addMember("Lee Not Interested", "+6591000005", finance, telegramChatId = "1005", scope = NotificationScope.None)
        setup.noTelegram = tenant.addMember("Max No Telegram", "+6591000006", design, scope = NotificationScope.Team)
        tenant.addMember("Ray Left", "+6591000007", design, status = MemberStatus.Removed, telegramChatId = "1006", scope = NotificationScope.All)
        setup.eiger = tenant.addFacility("Eiger", all = true)
        setup.field = tenant.addFacility("Field", all = true)
        return setup
    }

    private fun chats(telegram: FakeTelegram): List<Long> = telegram.messages.map { it.chatId }.sorted()

    @Test
    fun `The booker their team and everyone who asked to hear are told and nobody else`() = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0)

        setup.handle(setup.messages().single())

        // The booker (who asked for nothing), the team's, the "All" one. Not another team, not "None", not
        // someone with no Telegram, not someone who has left
        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
        val text = setup.telegram.messages.first().text
        assertTrue(text.contains("CREATED"))
        assertTrue(text.contains("Field"))
        assertTrue(text.contains("Booked by: Design / Sam Lee, 6591000001"))
        assertTrue(text.contains("Contact: Riley Chan, 6598765432"))
    }

    @Test
    fun `Times are in the tenants time zone rather than the servers`() = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0)

        setup.handle(setup.messages().single())

        val text = setup.telegram.messages.first().text
        assertTrue(text.contains(" 08:00 – ") && text.contains(" 10:00\n"))
    }

    @Test
    fun `Someone with no telegram who made the booking does not stop the others hearing`() = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0, by = setup.noTelegram)

        setup.handle(setup.messages().single())

        // Their team and the "All" one; there was nobody to tell in the booker's own chat
        assertEquals(listOf(1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `Someone who has blocked the bot is skipped and the others are still told`() = runBlocking {
        val setup = setUp()
        setup.telegram.blockedChatIds.add(1002)
        setup.book(setup.field, 8.0, 10.0)

        setup.handle(setup.messages().single())

        assertEquals(listOf(1001L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `A failure is tried again without telling twice the people who were told`() = runBlocking {
        val setup = setUp()
        setup.telegram.failingChatIds.add(1003)
        setup.book(setup.field, 8.0, 10.0)
        val message = setup.messages().single()

        assertFailsWith<Exception> { setup.handle(message) }

        assertEquals(listOf(1001L, 1002L), chats(setup.telegram))
        val saved = Payloads.decode<TelegramBookingPayload>(setup.messages().single().payloadText)
        assertEquals(2, saved.delivered.size)

        setup.telegram.failingChatIds.clear()
        setup.handle(setup.messages().single())

        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `An update says where it was and who changed it`() = runBlocking {
        val setup = setUp()
        val id = setup.book(setup.field, 8.0, 10.0)
        val booking = setup.tenant.repos.bookings.find(setup.tenant.tenantId, id)!!
        setup.tenant.repos.bookings.save(booking.copy(startsAt = at(12.0), endsAt = at(14.0)))
        setup.tell(BookingChange.Updated, listOf(id), setup.colleague, previous = booking.startsAt to booking.endsAt)

        setup.handle(setup.messages()[1])

        val text = setup.telegram.messages.first().text
        assertTrue(text.contains("UPDATED"))
        assertTrue(text.contains("Was: ") && text.contains(" 08:00 – ") && text.contains(" 10:00"))
        assertTrue(text.contains("Updated by: Design / Jo Park, 6591000002"))
        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `A change that does not move it has no was`() = runBlocking {
        val setup = setUp()
        val id = setup.book(setup.field, 8.0, 10.0)
        val booking = setup.tenant.repos.bookings.find(setup.tenant.tenantId, id)!!
        setup.tenant.repos.bookings.save(booking.copy(title = "Renamed"))
        setup.tell(BookingChange.Updated, listOf(id), setup.booker)

        setup.handle(setup.messages()[1])

        assertFalse(setup.telegram.messages.first().text.contains("Was:"))
    }

    @Test
    fun `A cancellation says who cancelled it`() = runBlocking {
        val setup = setUp()
        val id = setup.book(setup.field, 8.0, 10.0)
        val booking = setup.tenant.repos.bookings.find(setup.tenant.tenantId, id)!!
        setup.tenant.repos.bookings.save(booking.copy(cancelledAt = Instant.now()))
        setup.tell(BookingChange.Cancelled, listOf(id), setup.colleague)

        setup.handle(setup.messages()[1])

        val text = setup.telegram.messages.first().text
        assertTrue(text.contains("CANCELLED"))
        assertTrue(text.contains("Cancelled by: Design / Jo Park, 6591000002"))
    }

    @Test
    fun `Bookings made together are one message for each person`() = runBlocking {
        val setup = setUp()
        val batch = UUID.randomUUID()
        val ids = listOf(
            setup.insert(setup.field, 8.0, 10.0, days = 10, batch = batch),
            setup.insert(setup.eiger, 8.0, 10.0, days = 11, batch = batch),
            setup.insert(setup.field, 8.0, 10.0, days = 12, batch = batch),
        )
        setup.tell(BookingChange.Created, ids, setup.booker)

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
                payload = Json.parseToJsonElement(Payloads.encode(TelegramBookingPayload(bookingIds = listOf(UUID.randomUUID())))),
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
                payload = JsonPrimitive("{not json"),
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

    @ParameterizedTest
    @EnumSource(value = TenantStatus::class, names = ["Suspended", "PendingDeletion"])
    fun `Nobody is told about an organisation that cannot be used and what was not sent is not sent later`(status: TenantStatus) = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0)
        val message = setup.messages().single()
        setup.setStatus(status)
        val dispatcher = dispatcherFor(setup)

        dispatcher.processDue()

        assertTrue(setup.telegram.messages.isEmpty())
        assertEquals(OutboxStatus.Skipped, setup.messages().single { it.id == message.id }.status)

        // Made active again it is not sent, as it is about what happened then, and what happens next is
        setup.setStatus(TenantStatus.Active)
        dispatcher.processDue()
        assertTrue(setup.telegram.messages.isEmpty())
        setup.book(setup.eiger, 8.0, 10.0)
        dispatcher.processDue()
        assertEquals(listOf(1001L, 1002L, 1003L), chats(setup.telegram))
    }

    @Test
    fun `A message taken just before the organisation was suspended tells nobody either`() = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0)
        setup.setStatus(TenantStatus.Suspended)

        // Handled directly, as if the dispatcher had taken it a moment before
        setup.handle(setup.messages().single())

        assertTrue(setup.telegram.messages.isEmpty())
    }

    @Test
    fun `Each person told is counted by whether it got to them and how long telegram took is timed`() = runBlocking {
        val setup = setUp()
        setup.telegram.blockedChatIds.add(1002)
        setup.telegram.failingChatIds.add(1003)
        setup.book(setup.field, 8.0, 10.0)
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
        setup.book(setup.field, 8.0, 10.0)
        setup.setStatus(TenantStatus.Suspended)
        MetricsRecorder().use { metrics ->
            setup.handle(setup.messages().single(), metrics.metrics)

            assertEquals(0.0, metrics.sum("bookaspace.telegram.messages"))
            assertEquals(0L, metrics.recorded("bookaspace.telegram.send.duration"))
        }
    }
}
