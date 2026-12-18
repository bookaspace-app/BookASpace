package app.bookaspace.calendarsync

import app.bookaspace.app.HttpClients
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingCalendarEvent
import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.facilities.Facility
import app.bookaspace.outbox.CalendarBookingPayload
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxDispatcher
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxOptions
import app.bookaspace.outbox.OutboxPermanentFailureException
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.CalendarConnectionStatus
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.testing.FakeGoogle
import app.bookaspace.testing.MetricsRecorder
import app.bookaspace.testing.TestTenant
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
    private val calendarId = "tenant-calendar"

    private val singapore = ZoneOffset.ofHours(8)

    private fun at(hours: Double, days: Long = 10): OffsetDateTime {
        val today = OffsetDateTime.now(ZoneOffset.UTC).withOffsetSameInstant(singapore)
        return OffsetDateTime.of(today.year, today.monthValue, today.dayOfMonth, 0, 0, 0, 0, singapore).plusDays(days).plusSeconds((hours * 3600).toLong())
    }

    private val closeables = mutableListOf<AutoCloseable>()

    @AfterTest
    fun close() {
        closeables.forEach { it.close() }
        closeables.clear()
    }

    private inner class Setup(val tenant: TestTenant, val google: FakeGoogle, val calendar: GoogleCalendar, val signal: OutboxSignal, val metrics: BookASpaceMetrics) {
        lateinit var booker: UUID
        lateinit var team: UUID
        lateinit var field: UUID
        lateinit var studio: UUID

        val repos: Repositories get() = tenant.repos

        private val calendarOutbox = CalendarOutbox(tenant.repos, OutboxWriter(tenant.repos))

        suspend fun connect(calendarId: String = this@CalendarBookingSyncTests.calendarId) {
            repos.tenants.saveCalendarConnection(CalendarConnection(tenantId = tenant.tenantId, calendarId = calendarId))
        }

        fun events(calendarId: String = this@CalendarBookingSyncTests.calendarId): List<JsonObject> = google.events(calendarId)

        suspend fun newClient(): Database = tenant.newClient().also { closeables += it }

        fun handler(db: Database) = CalendarBookingSync(Repositories(db), calendar, metrics)

        suspend fun dispatcher(): OutboxDispatcher =
            OutboxDispatcher(Repositories(newClient()), listOf(handler(newClient())), signal, OutboxOptions(tenantId = tenant.tenantId, maxAttempts = 3), metrics)

        suspend fun dispatch() {
            dispatcher().processDue()
        }

        suspend fun messages(): List<OutboxMessage> = repos.outbox.forTenant(tenant.tenantId).filter { it.type == CalendarOutbox.MESSAGE_TYPE }

        suspend fun makeAllDue() {
            messages().filter { it.status == OutboxStatus.Pending }.forEach { repos.outbox.save(it.copy(nextAttemptAt = Instant.now().minusSeconds(60))) }
        }

        suspend fun state(bookingId: UUID): BookingCalendarEvent? = repos.bookings.calendarEvent(bookingId)

        suspend fun connection(): CalendarConnection = repos.tenants.calendarConnection(tenant.tenantId)!!

        fun googleCalls(): Int = google.requests.count { it.path.contains("calendars/$calendarId/events") }

        suspend fun plan(all: Boolean = false): Int = CalendarSyncPlanner.enqueueOutOfDate(Repositories(newClient()), signal, tenant.tenantId, all)

        suspend fun setStatus(status: TenantStatus) {
            repos.tenants.save(repos.tenants.find(tenant.tenantId)!!.copy(status = status))
        }

        suspend fun setConnectionStatus(status: CalendarConnectionStatus) {
            repos.tenants.saveCalendarConnection(connection().copy(status = status))
        }

        suspend fun reconciler() = CalendarReconciler(Repositories(newClient()), signal, OutboxOptions(tenantId = tenant.tenantId), CalendarSyncOptions())

        /** A booking by the booker, made as the bookings are: with the message that says its event is out of date, if the tenant has a calendar. */
        suspend fun book(facility: UUID, from: Double, to: Double, days: Long = 10): Booking {
            val booking =
                Booking(
                    id = UUID.randomUUID(),
                    tenantId = tenant.tenantId,
                    facilityId = facility,
                    startsAt = at(from, days).toInstant(),
                    endsAt = at(to, days).toInstant(),
                    title = "Team meeting",
                    description = "Bring water",
                    contactName = "Alex Tan",
                    contactPhone = "6598765432",
                    bookedByMemberId = booker,
                    teamId = team,
                )
            save(booking)
            return booking
        }

        /** The booking as it is changed: its revision goes up. */
        suspend fun change(booking: Booking, title: String): Booking = booking.copy(title = title, revision = booking.revision + 1).also { save(it) }

        suspend fun cancel(booking: Booking): Booking = booking.cancel(booker, Instant.now()).also { save(it) }

        private suspend fun save(booking: Booking) {
            tenant.db.transaction {
                repos.bookings.save(booking)
                calendarOutbox.enqueue(tenant.tenantId, listOf(booking.id))
            }
        }
    }

    private suspend fun setUp(connected: Boolean = true, metrics: BookASpaceMetrics = BookASpaceMetrics.noop()): Setup {
        val tenant = TestTenant.create()
        val google = FakeGoogle()
        val http = HttpClients.create(google.engine).also { closeables += it }
        val calendar = GoogleCalendar(http, null)
        val signal = OutboxSignal()
        val setup = Setup(tenant, google, calendar, signal, metrics)
        setup.team = tenant.addTeam("Design team")
        setup.booker = tenant.addMember("Sam Lee", "+$bookerPhone", setup.team)
        setup.field = UUID.randomUUID().also { tenant.repos.facilities.insert(Facility(id = it, tenantId = tenant.tenantId, name = "Main Hall", category = "Ground floor", isAvailableToAll = true)) }
        setup.studio = tenant.addFacility("Studio", all = true)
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
        val booking = setup.book(setup.field, 8.0, 10.0)

        setup.dispatch()

        val event = setup.events().single()
        assertEquals(idOf(booking), event.string("id"))
        assertEquals("Design team Team meeting", event.string("summary"))
        assertEquals("Main Hall (Ground floor)", event.string("location"))
        assertContains(event.string("description"), "Contact: Alex Tan / 6598765432")
        assertContains(event.string("description"), "Booked by: Design team / Sam Lee")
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
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.dispatch()
        val changed = setup.change(booking.copy(startsAt = at(12.0).toInstant(), endsAt = at(14.0).toInstant()), "Renamed")

        setup.dispatch()

        val event = setup.events().single()
        assertEquals("Design team Renamed", event.string("summary"))
        assertEquals(at(12.0).toInstant(), OffsetDateTime.parse(event.string("start", "dateTime")).toInstant())
        assertEquals(2, setup.state(booking.id)!!.syncedRevision)

        setup.cancel(changed)
        setup.dispatch()

        assertTrue(setup.events().isEmpty())
        assertNull(setup.state(booking.id))
    }

    @Test
    fun `Every booking in a batch is added`() = runBlocking {
        val setup = setUp()
        val bookings = listOf(setup.book(setup.field, 8.0, 10.0, 10), setup.book(setup.studio, 8.0, 10.0, 11), setup.book(setup.field, 8.0, 10.0, 12))

        setup.dispatch()

        assertEquals(bookings.map { idOf(it) }.sorted(), setup.events().map { it.string("id") }.sorted())
    }

    @Test
    fun `An event that is already in the calendar is updated not added a second time`() = runBlocking {
        // As with a calendar that already has events with the IDs bookings will keep
        val setup = setUp(connected = false)
        setup.connect(FakeGoogle.CARBON_COPY_CALENDAR)
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.google.addEvent(FakeGoogle.CARBON_COPY_CALENDAR, booking.id, "Old title", at(8.0), at(10.0))
        val added = setup.google.requests.count { it.method == HttpMethod.Post }

        setup.dispatch()

        val event = setup.events(FakeGoogle.CARBON_COPY_CALENDAR).single()
        assertEquals("Design team Team meeting", event.string("summary"))
        assertEquals(added, setup.google.requests.count { it.method == HttpMethod.Post })
    }

    @Test
    fun `An event whose id was used by one that was deleted is brought back`() = runBlocking {
        val setup = setUp()
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.dispatch()
        // Deleted by hand in the calendar
        setup.google.removeEvent(calendarId, booking.id)
        assertTrue(setup.events().isEmpty())

        setup.change(booking, "Renamed")
        setup.dispatch()

        assertEquals("Design team Renamed", setup.events().single().string("summary"))
    }

    @Test
    fun `A booking that is up to date is not sent again`() = runBlocking {
        val setup = setUp()
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.dispatch()
        val calls = setup.googleCalls()
        OutboxWriter(setup.tenant.repos).enqueue(setup.tenant.tenantId, CalendarOutbox.MESSAGE_TYPE, CalendarBookingPayload(bookingId = booking.id))

        setup.dispatch()

        assertEquals(calls, setup.googleCalls())
        assertEquals(listOf(OutboxStatus.Done), setup.messages().map { it.status }.distinct())
    }

    @Test
    fun `Cancelling what is not in the calendar is fine`() = runBlocking {
        val setup = setUp()
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.cancel(booking)

        setup.dispatch()

        assertTrue(setup.events().isEmpty())
        assertEquals(listOf(OutboxStatus.Done), setup.messages().map { it.status }.distinct())
    }

    @Test
    fun `A calendar that is refused is marked failed and nothing more is sent to it`() = runBlocking {
        val setup = setUp()
        setup.google.forbiddenCalendars.add(calendarId)
        setup.book(setup.field, 8.0, 10.0)

        setup.dispatch()

        val message = setup.messages().single()
        assertEquals(OutboxStatus.Dead, message.status)
        val connection = setup.connection()
        assertEquals(CalendarConnectionStatus.Failed, connection.status)
        assertContains(connection.lastError!!, "403")

        // And it isn't tried for the next booking, until it is put right
        setup.book(setup.field, 12.0, 14.0)
        assertEquals(1, setup.messages().size)
    }

    @Test
    fun `A problem at Googles end is tried again later`() = runBlocking {
        val setup = setUp()
        setup.google.failingCalendars.add(calendarId)
        setup.book(setup.field, 8.0, 10.0)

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
        setup.book(setup.field, 8.0, 10.0)

        setup.dispatch()

        assertEquals(OutboxStatus.Pending, setup.messages().single().status)
        assertEquals(CalendarConnectionStatus.Active, setup.connection().status)
    }

    @Test
    fun `A slow send of an old version does not leave the calendar out of date`() = runBlocking {
        val setup = setUp()
        val booking = setup.book(setup.field, 8.0, 10.0)
        // Another instance sends the version that came next while this one's is still on its way to Google, and lands first
        setup.google.latency = Duration.ofMillis(800)

        val slow = CoroutineScope(Dispatchers.IO).async { setup.dispatch() }

        delay(300)
        setup.google.latency = Duration.ZERO
        setup.change(booking, "Renamed")
        setup.dispatch()
        withTimeout(30_000) { slow.await() }

        // The slow one has landed on top of it by now, so the calendar is out of date, and the slow one knows
        setup.makeAllDue()
        setup.dispatch()

        assertEquals("Design team Renamed", setup.events().single().string("summary"))
        assertEquals(2, setup.state(booking.id)!!.syncedRevision)
        assertEquals(listOf(OutboxStatus.Done), setup.messages().map { it.status }.distinct())
    }

    @Test
    fun `Cancelling removes an event that was there before it was ever sent`() = runBlocking {
        // From before bookings were in the database, so there is no record of sending it
        val setup = setUp(connected = false)
        setup.connect(FakeGoogle.CARBON_COPY_CALENDAR)
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.google.addEvent(FakeGoogle.CARBON_COPY_CALENDAR, booking.id, "Old title", at(8.0), at(10.0))
        setup.cancel(booking)

        setup.dispatch()

        assertTrue(setup.events(FakeGoogle.CARBON_COPY_CALENDAR).isEmpty())
    }

    @Test
    fun `Nothing is sent for a tenant with no calendar`() = runBlocking {
        val setup = setUp(connected = false)

        setup.book(setup.field, 8.0, 10.0)
        setup.dispatch()

        assertTrue(setup.messages().isEmpty())
        assertTrue(setup.google.requests.isEmpty())
    }

    @Test
    fun `A message for a calendar that was turned off does nothing`() = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0)
        setup.setConnectionStatus(CalendarConnectionStatus.Disabled)

        setup.dispatch()

        assertTrue(setup.google.requests.isEmpty())
        assertEquals(OutboxStatus.Done, setup.messages().single().status)
    }

    @Test
    fun `Bookings made before the calendar was connected are all sent when it is`() = runBlocking {
        val setup = setUp(connected = false)
        val bookings = listOf(setup.book(setup.field, 8.0, 10.0, 10), setup.book(setup.studio, 8.0, 10.0, 11), setup.book(setup.field, 8.0, 10.0, 12))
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
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.dispatch()
        setup.google.failingCalendars.add(calendarId)
        setup.change(booking, "Renamed")
        // Given up on, as if it had been out of reach for a long time
        setup.messages().filter { it.status == OutboxStatus.Pending }.forEach { setup.repos.outbox.save(it.copy(status = OutboxStatus.Dead)) }
        setup.google.failingCalendars.clear()

        val found = setup.plan()
        setup.dispatch()

        assertEquals(1, found)
        assertEquals("Design team Renamed", setup.events().single().string("summary"))
    }

    @Test
    fun `Asking for everything puts back what was changed in the calendar by hand`() = runBlocking {
        val setup = setUp()
        val booking = setup.book(setup.field, 8.0, 10.0)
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
        val booking = setup.book(setup.field, 8.0, 10.0)
        setup.connect()
        setup.plan()
        setup.dispatch()
        // Cancelled while the calendar was not connected to any more
        setup.setConnectionStatus(CalendarConnectionStatus.Disabled)
        setup.cancel(booking)
        setup.setConnectionStatus(CalendarConnectionStatus.Active)

        val found = setup.plan()
        setup.dispatch()

        assertEquals(1, found)
        assertTrue(setup.events().isEmpty())
    }

    @Test
    fun `Bookings that ended long ago are left alone`() = runBlocking {
        val setup = setUp(connected = false)
        setup.book(setup.field, 8.0, 10.0, days = -30)
        setup.book(setup.field, 8.0, 10.0, days = 5)
        setup.connect()

        assertEquals(1, setup.plan())
    }

    @Test
    fun `Changing the calendar sends everything again`() = runBlocking {
        val setup = setUp()
        setup.book(setup.field, 8.0, 10.0)
        setup.dispatch()
        assertEquals(0, setup.plan())

        setup.repos.tenants.saveCalendarConnection(setup.connection().copy(calendarId = "another-calendar"))

        assertEquals(1, setup.plan())
    }

    @Test
    fun `A calendar that is not working is left alone`() = runBlocking {
        val setup = setUp(connected = false)
        setup.book(setup.field, 8.0, 10.0)

        assertEquals(0, setup.plan())

        setup.connect()
        setup.setConnectionStatus(CalendarConnectionStatus.Failed)
        assertEquals(0, setup.plan())
    }

    @Test
    fun `The reconciler finds what is out of date for the tenants it is for`() = runBlocking {
        val setup = setUp(connected = false)
        val other = setUp(connected = false)
        setup.book(setup.field, 8.0, 10.0)
        other.book(other.field, 8.0, 10.0)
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
        setup.book(setup.field, 8.0, 10.0)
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
        setup.book(setup.field, 8.0, 10.0)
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
        setup.book(setup.field, 8.0, 10.0)
        setup.book(setup.field, 12.0, 14.0)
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
        assertEquals(1.0, recorder.sum("bookaspace.calendar.connections.failed"))
    }

    @Test
    fun `A calendar that Google refuses is counted and nothing more is sent or counted for it`() = runBlocking {
        val recorder = MetricsRecorder()
        val setup = setUp(metrics = recorder.metrics)
        setup.google.forbiddenCalendars.add(calendarId)
        setup.book(setup.field, 8.0, 10.0)
        recorder.mark()

        setup.dispatch()
        setup.book(setup.field, 12.0, 14.0)
        setup.dispatch()

        assertEquals(1.0, recorder.sum("bookaspace.calendar.connections.failed"))
    }

    @Test
    fun `A problem at Googles end is not counted as a calendar that was refused`() = runBlocking {
        val recorder = MetricsRecorder()
        val setup = setUp(metrics = recorder.metrics)
        setup.google.failingCalendars.add(calendarId)
        setup.book(setup.field, 8.0, 10.0)
        recorder.mark()

        setup.dispatch()

        assertEquals(0.0, recorder.sum("bookaspace.calendar.connections.failed"))
        assertEquals(1.0, recorder.sum("bookaspace.outbox.messages", "type" to CalendarOutbox.MESSAGE_TYPE, "outcome" to "retry"))
    }
}
