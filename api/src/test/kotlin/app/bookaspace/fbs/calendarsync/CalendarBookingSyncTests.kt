package app.bookaspace.fbs.calendarsync

import app.bookaspace.fbs.bookings.BookingService
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.BookingCalendarEvent
import app.bookaspace.fbs.data.entities.BookingCalendarEvents
import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.entities.OutboxMessages
import app.bookaspace.fbs.data.entities.OutboxStatus
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.notifications.BookingServices
import app.bookaspace.fbs.outbox.CalendarBookingPayload
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.outbox.OutboxDispatcher
import app.bookaspace.fbs.outbox.OutboxOptions
import app.bookaspace.fbs.outbox.OutboxPermanentFailureException
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.OutboxWriter
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.testing.FakeGoogle
import app.bookaspace.fbs.testing.MetricsRecorder
import app.bookaspace.fbs.testing.TestTenant
import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/** Copying bookings to a tenant's Google Calendar, against the database and a fake Google. */
class CalendarBookingSyncTests {
    private val bookerPhone = "6591000001"
    private val colleaguePhone = "6591000002"
    private val calendarId = "tenant-calendar"

    private val singapore = ZoneOffset.ofHours(8)

    private fun at(hours: Double, days: Long = 10): OffsetDateTime {
        val today = OffsetDateTime.now(ZoneOffset.UTC).withOffsetSameInstant(singapore)
        return OffsetDateTime.of(today.year, today.monthValue, today.dayOfMonth, 0, 0, 0, 0, singapore).plusDays(days).plusSeconds((hours * 3600).toLong())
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

    private val closeables = mutableListOf<AutoCloseable>()

    @AfterTest
    fun close() {
        closeables.forEach { it.close() }
        closeables.clear()
    }

    private inner class Setup(val tenant: TestTenant, val google: FakeGoogle, val calendar: GoogleCalendar, val signal: OutboxSignal, val metrics: FbsMetrics) {
        lateinit var service: BookingService
        lateinit var booker: UUID

        val db: Database get() = tenant.db

        suspend fun connect(calendarId: String = this@CalendarBookingSyncTests.calendarId) {
            db.insert(CalendarConnections, CalendarConnection(id = UUID.randomUUID(), tenantId = tenant.tenantId, calendarId = calendarId))
        }

        fun events(calendarId: String = this@CalendarBookingSyncTests.calendarId): List<JsonObject> = google.events(calendarId)

        suspend fun newClient(): Database = tenant.newClient().also { closeables += it }

        fun handler(db: Database) = CalendarBookingSync(db, calendar, metrics)

        suspend fun dispatcher(): OutboxDispatcher =
            OutboxDispatcher(newClient(), listOf(handler(newClient())), signal, OutboxOptions(tenantId = tenant.tenantId, maxAttempts = 3), metrics)

        suspend fun dispatch() {
            dispatcher().processDue()
        }

        suspend fun messages(type: String = CalendarOutbox.MESSAGE_TYPE): List<OutboxMessage> =
            db.select(OutboxMessages, "WHERE TenantId = ? AND Type = ? ORDER BY CreatedAt", tenant.tenantId, type)

        suspend fun makeAllDue() {
            db.execute("UPDATE OutboxMessage SET NextAttemptAt = ? WHERE TenantId = ? AND Status = ?", Instant.now().minusSeconds(60), tenant.tenantId, OutboxStatus.Pending)
        }

        suspend fun state(bookingId: UUID): BookingCalendarEvent? = db.selectOne(BookingCalendarEvents, "WHERE BookingId = ?", bookingId)

        suspend fun connection(): CalendarConnection = db.select(CalendarConnections, "WHERE TenantId = ?", tenant.tenantId).single()

        fun googleCalls(): Int = google.requests.count { it.path.contains("calendars/$calendarId/events") }

        suspend fun plan(all: Boolean = false): Int = CalendarSyncPlanner.enqueueOutOfDate(newClient(), signal, tenant.tenantId, all)

        suspend fun setStatus(status: TenantStatus) {
            db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", status, tenant.tenantId)
        }

        suspend fun setConnectionStatus(status: CalendarConnectionStatus) {
            db.execute("UPDATE CalendarConnection SET Status = ? WHERE TenantId = ?", status, tenant.tenantId)
        }

        suspend fun reconciler() = CalendarReconciler(newClient(), signal, OutboxOptions(tenantId = tenant.tenantId), CalendarSyncOptions())
    }

    private suspend fun setUp(connected: Boolean = true, metrics: FbsMetrics = FbsMetrics.noop()): Setup {
        val tenant = TestTenant.create()
        val google = FakeGoogle()
        val http = HttpClient(google.engine).also { closeables += it }
        val calendar = GoogleCalendar(http, null)
        val signal = OutboxSignal()
        val alpha = tenant.addUnit("Alpha")
        tenant.addFacility("Field", all = true)
        tenant.addFacility("Eiger", all = true)
        val setup = Setup(tenant, google, calendar, signal, metrics)
        setup.booker = tenant.addMember("CPT Booker", "+$bookerPhone", alpha)
        tenant.addMember("LTA Colleague", "+$colleaguePhone", alpha)
        setup.service = BookingServices.forTenant(tenant, setup.newClient())
        if (connected) setup.connect()
        return setup
    }

    private fun JsonObject.string(vararg path: String): String {
        var current = this
        for (name in path.dropLast(1)) current = current.getValue(name).jsonObject
        return current.getValue(path.last()).jsonPrimitive.content
    }

    private fun idOf(booking: Booking) = booking.id.toString().replace("-", "")

    @Test
    fun `A booking is added to the calendar with its details`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))

        setup.dispatch()

        val event = setup.events().single()
        assertEquals(idOf(booking), event.string("id"))
        assertEquals("Alpha Section training", event.string("summary"))
        assertEquals("Field (Group)", event.string("location"))
        assertContains(event.string("description"), "Point of contact: SGT Poc / 6598765432")
        assertContains(event.string("description"), "Booked by: Alpha / CPT Booker")
        assertContains(event.string("description"), "Number: 6591000001")
        assertContains(event.string("description"), "Bring water")
        assertEquals(at(8.0).toInstant(), OffsetDateTime.parse(event.string("start", "dateTime")).toInstant())
        assertEquals("Asia/Singapore", event.string("start", "timeZone"))
        val state = setup.state(booking.id)!!
        assertEquals(1, state.syncedRevision)
        assertEquals(calendarId, state.calendarId)
        assertEquals(idOf(booking), state.eventId)
    }

    @Test
    fun `A change updates the event and a cancellation removes it`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.dispatch()
        val change = newBooking("Field", 12.0, 14.0)
        change.id = booking.id
        change.conduct = "Renamed"

        setup.service.update(change, colleaguePhone, checkForClash = true)
        setup.dispatch()

        val event = setup.events().single()
        assertEquals("Alpha Renamed", event.string("summary"))
        assertEquals(at(12.0).toInstant(), OffsetDateTime.parse(event.string("start", "dateTime")).toInstant())
        assertEquals(2, setup.state(booking.id)!!.syncedRevision)

        setup.service.delete(booking.id, colleaguePhone)
        setup.dispatch()

        assertTrue(setup.events().isEmpty())
        assertNull(setup.state(booking.id))
    }

    @Test
    fun `Every booking in a batch is added`() = runBlocking {
        val setup = setUp()
        val bookings = listOf(newBooking("Field", 8.0, 10.0, 10), newBooking("Eiger", 8.0, 10.0, 11), newBooking("Field", 8.0, 10.0, 12))
        setup.service.create(bookings)

        setup.dispatch()

        assertEquals(bookings.map { idOf(it) }.sorted(), setup.events().map { it.string("id") }.sorted())
    }

    @Test
    fun `An event that is already in the calendar is updated not added a second time`() = runBlocking {
        // As with 3SIB's calendar, which already has events with the IDs bookings will keep
        val setup = setUp(connected = false)
        setup.connect(FakeGoogle.CARBON_COPY_CALENDAR)
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.google.addBooking(Booking(id = booking.id, conduct = "Old title", facilityName = "Field", startDateTime = at(8.0), endDateTime = at(10.0), userPhone = bookerPhone))
        val added = setup.google.requests.count { it.method == HttpMethod.Post }

        setup.dispatch()

        val event = setup.events(FakeGoogle.CARBON_COPY_CALENDAR).single()
        assertEquals("Alpha Section training", event.string("summary"))
        assertEquals(added, setup.google.requests.count { it.method == HttpMethod.Post })
    }

    @Test
    fun `An event whose id was used by one that was deleted is brought back`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.dispatch()
        // Deleted by hand in the calendar
        setup.google.removeEvent(calendarId, booking.id)
        assertTrue(setup.events().isEmpty())
        val change = newBooking("Field", 8.0, 10.0)
        change.id = booking.id
        change.conduct = "Renamed"

        setup.service.update(change, bookerPhone, checkForClash = false)
        setup.dispatch()

        assertEquals("Alpha Renamed", setup.events().single().string("summary"))
    }

    @Test
    fun `A booking that is up to date is not sent again`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.dispatch()
        val calls = setup.googleCalls()
        OutboxWriter(setup.db).enqueue(setup.tenant.tenantId, CalendarOutbox.MESSAGE_TYPE, CalendarBookingPayload(bookingId = booking.id))

        setup.dispatch()

        assertEquals(calls, setup.googleCalls())
        assertEquals(listOf(OutboxStatus.Done), setup.messages().map { it.status }.distinct())
    }

    @Test
    fun `Cancelling what is not in the calendar is fine`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.service.delete(booking.id, bookerPhone)

        setup.dispatch()

        assertTrue(setup.events().isEmpty())
        assertEquals(listOf(OutboxStatus.Done), setup.messages().map { it.status }.distinct())
    }

    @Test
    fun `A calendar that is refused is marked failed and nothing more is sent to it`() = runBlocking {
        val setup = setUp()
        setup.google.forbiddenCalendars.add(calendarId)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        setup.dispatch()

        val message = setup.messages().single()
        assertEquals(OutboxStatus.Dead, message.status)
        val connection = setup.connection()
        assertEquals(CalendarConnectionStatus.Failed, connection.status)
        assertContains(connection.lastError!!, "403")

        // And it isn't tried for the next booking, until it is put right
        setup.service.create(listOf(newBooking("Field", 12.0, 14.0)))
        assertEquals(1, setup.messages().size)
    }

    @Test
    fun `A problem at Googles end is tried again later`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.google.failingCalendars.add(calendarId)
        setup.service.create(listOf(booking))

        setup.dispatch()

        val message = setup.messages().single()
        assertEquals(OutboxStatus.Pending, message.status)
        assertNotNull(message.lastError)
        assertEquals(CalendarConnectionStatus.Active, setup.connection().status)

        setup.google.failingCalendars.clear()
        setup.makeAllDue()
        setup.dispatch()

        assertEquals(1, setup.events().size)
        assertEquals(OutboxStatus.Done, setup.messages().single().status)
    }

    @Test
    fun `Being told to slow down is tried again and does not fail the calendar`() = runBlocking {
        val setup = setUp()
        setup.google.rateLimitedCalendars.add(calendarId)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        setup.dispatch()

        assertEquals(OutboxStatus.Pending, setup.messages().single().status)
        assertEquals(CalendarConnectionStatus.Active, setup.connection().status)
    }

    @Test
    fun `A slow send of an old version does not leave the calendar out of date`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        // Another instance sends the version that came next while this one's is still on its way to Google, and lands first
        setup.google.latency = Duration.ofMillis(800)

        val slow = CoroutineScope(Dispatchers.IO).async { setup.dispatch() }

        delay(300)
        setup.google.latency = Duration.ZERO
        val change = newBooking("Field", 8.0, 10.0)
        change.id = booking.id
        change.conduct = "Renamed"
        setup.service.update(change, bookerPhone, checkForClash = false)
        setup.dispatch()
        withTimeout(30_000) { slow.await() }

        // The slow one has landed on top of it by now, so the calendar is out of date, and the slow one knows
        setup.makeAllDue()
        setup.dispatch()

        assertEquals("Alpha Renamed", setup.events().single().string("summary"))
        assertEquals(2, setup.state(booking.id)!!.syncedRevision)
        assertEquals(listOf(OutboxStatus.Done), setup.messages().map { it.status }.distinct())
    }

    @Test
    fun `Cancelling removes an event that was there before it was ever sent`() = runBlocking {
        // From before bookings were in the database, so there is no record of sending it
        val setup = setUp(connected = false)
        setup.connect(FakeGoogle.CARBON_COPY_CALENDAR)
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.google.addBooking(Booking(id = booking.id, conduct = "Old title", facilityName = "Field", startDateTime = at(8.0), endDateTime = at(10.0), userPhone = bookerPhone))
        setup.service.delete(booking.id, bookerPhone)

        setup.dispatch()

        assertTrue(setup.events(FakeGoogle.CARBON_COPY_CALENDAR).isEmpty())
    }

    @Test
    fun `Nothing is sent for a tenant with no calendar`() = runBlocking {
        val setup = setUp(connected = false)

        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        setup.dispatch()

        assertTrue(setup.messages().isEmpty())
        assertTrue(setup.google.requests.isEmpty())
    }

    @Test
    fun `A message for a calendar that was turned off does nothing`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.setConnectionStatus(CalendarConnectionStatus.Disabled)

        setup.dispatch()

        assertTrue(setup.google.requests.isEmpty())
        assertEquals(OutboxStatus.Done, setup.messages().single().status)
    }

    @Test
    fun `Bookings made before the calendar was connected are all sent when it is`() = runBlocking {
        val setup = setUp(connected = false)
        val bookings = listOf(newBooking("Field", 8.0, 10.0, 10), newBooking("Eiger", 8.0, 10.0, 11), newBooking("Field", 8.0, 10.0, 12))
        setup.service.create(bookings)
        assertTrue(setup.messages().isEmpty())

        setup.connect()
        val found = setup.plan()
        setup.dispatch()

        assertEquals(3, found)
        assertEquals(bookings.map { idOf(it) }.sorted(), setup.events().map { it.string("id") }.sorted())
        assertEquals(0, setup.plan())
    }

    @Test
    fun `A booking that changed while the calendar was out of reach is found`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.dispatch()
        setup.google.failingCalendars.add(calendarId)
        val change = newBooking("Field", 8.0, 10.0)
        change.id = booking.id
        change.conduct = "Renamed"
        setup.service.update(change, bookerPhone, checkForClash = false)
        // Given up on, as if it had been out of reach for a long time
        setup.db.execute("UPDATE OutboxMessage SET Status = ? WHERE TenantId = ? AND Status = ?", OutboxStatus.Dead, setup.tenant.tenantId, OutboxStatus.Pending)
        setup.google.failingCalendars.clear()

        val found = setup.plan()
        setup.dispatch()

        assertEquals(1, found)
        assertEquals("Alpha Renamed", setup.events().single().string("summary"))
    }

    @Test
    fun `Asking for everything puts back what was changed in the calendar by hand`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.dispatch()
        setup.google.removeEvent(calendarId, booking.id)

        assertEquals(0, setup.plan())
        val found = setup.plan(all = true)
        setup.dispatch()

        assertEquals(1, found)
        assertEquals(1, setup.events().size)
    }

    @Test
    fun `The event of a booking cancelled since is found`() = runBlocking {
        val setup = setUp(connected = false)
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.connect()
        setup.plan()
        setup.dispatch()
        // Cancelled while the calendar was not connected to any more
        setup.setConnectionStatus(CalendarConnectionStatus.Disabled)
        setup.service.delete(booking.id, bookerPhone)
        setup.setConnectionStatus(CalendarConnectionStatus.Active)

        val found = setup.plan()
        setup.dispatch()

        assertEquals(1, found)
        assertTrue(setup.events().isEmpty())
    }

    @Test
    fun `Bookings that ended long ago are left alone`() = runBlocking {
        val setup = setUp(connected = false)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0, days = -30), newBooking("Field", 8.0, 10.0, days = 5)))
        setup.connect()

        assertEquals(1, setup.plan())
    }

    @Test
    fun `Changing the calendar sends everything again`() = runBlocking {
        val setup = setUp()
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        setup.dispatch()
        assertEquals(0, setup.plan())

        setup.db.execute("UPDATE CalendarConnection SET CalendarId = ? WHERE TenantId = ?", "another-calendar", setup.tenant.tenantId)

        assertEquals(1, setup.plan())
    }

    @Test
    fun `A calendar that is not working is left alone`() = runBlocking {
        val setup = setUp(connected = false)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        assertEquals(0, setup.plan())

        setup.connect()
        setup.setConnectionStatus(CalendarConnectionStatus.Failed)
        assertEquals(0, setup.plan())
    }

    @Test
    fun `The reconciler finds what is out of date for the tenants it is for`() = runBlocking {
        val setup = setUp(connected = false)
        val other = setUp(connected = false)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        other.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        setup.connect()
        other.connect()
        val reconciler = setup.reconciler()

        val found = reconciler.runOnce()

        assertEquals(1, found)
        assertEquals(1, setup.messages().size)
        assertTrue(other.messages().isEmpty())
    }

    @ParameterizedTest
    @EnumSource(value = TenantStatus::class, names = ["Suspended", "PendingDeletion"])
    fun `Nothing is sent to the calendar of an organisation that cannot be used and it catches up when it can be`(status: TenantStatus) = runBlocking {
        val setup = setUp()
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        setup.setStatus(status)

        setup.dispatch()

        assertTrue(setup.google.requests.isEmpty())
        val waiting = setup.messages().single()
        assertEquals(OutboxStatus.Pending, waiting.status)
        assertEquals(0, waiting.attempts)

        setup.setStatus(TenantStatus.Active)
        setup.dispatch()

        assertEquals(1, setup.events().size)
        assertEquals(OutboxStatus.Done, setup.messages().single().status)
    }

    @Test
    fun `What puts a calendar right leaves that of an organisation that cannot be used alone until it can be`() = runBlocking {
        val setup = setUp(connected = false)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        setup.connect()
        setup.setStatus(TenantStatus.Suspended)
        val reconciler = setup.reconciler()

        assertEquals(0, setup.plan())
        assertEquals(0, reconciler.runOnce())
        assertTrue(setup.messages().isEmpty())

        setup.setStatus(TenantStatus.Active)
        assertEquals(1, reconciler.runOnce())
    }

    @Test
    fun `A calendar that Google refuses is counted once even when messages find it out at the same moment`() = runBlocking {
        val recorder = MetricsRecorder()
        val setup = setUp(metrics = recorder.metrics)
        setup.google.forbiddenCalendars.add(calendarId)
        // Slow enough that both have seen the calendar working before either has been refused
        setup.google.latency = Duration.ofMillis(400)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        setup.service.create(listOf(newBooking("Field", 12.0, 14.0)))
        val messages = setup.messages()
        val handler = setup.handler(setup.newClient())
        recorder.mark()

        messages
            .map { message ->
                CoroutineScope(Dispatchers.IO).async {
                    try {
                        handler.handle(message)
                    } catch (_: OutboxPermanentFailureException) {
                        // Refused, as it was
                    }
                }
            }
            .awaitAll()

        assertEquals(2, messages.size)
        assertEquals(2, setup.googleCalls())
        assertEquals(CalendarConnectionStatus.Failed, setup.connection().status)
        assertEquals(1.0, recorder.sum("fbs.calendar.connections.failed"))
    }

    @Test
    fun `A calendar that Google refuses is counted and nothing more is sent or counted for it`() = runBlocking {
        val recorder = MetricsRecorder()
        val setup = setUp(metrics = recorder.metrics)
        setup.google.forbiddenCalendars.add(calendarId)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        recorder.mark()

        setup.dispatch()
        setup.service.create(listOf(newBooking("Field", 12.0, 14.0)))
        setup.dispatch()

        assertEquals(1.0, recorder.sum("fbs.calendar.connections.failed"))
    }

    @Test
    fun `A problem at Googles end is not counted as a calendar that was refused`() = runBlocking {
        val recorder = MetricsRecorder()
        val setup = setUp(metrics = recorder.metrics)
        setup.google.failingCalendars.add(calendarId)
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        recorder.mark()

        setup.dispatch()

        assertEquals(0.0, recorder.sum("fbs.calendar.connections.failed"))
        assertEquals(1.0, recorder.sum("fbs.outbox.messages", "type" to CalendarOutbox.MESSAGE_TYPE, "outcome" to "retry"))
    }
}
