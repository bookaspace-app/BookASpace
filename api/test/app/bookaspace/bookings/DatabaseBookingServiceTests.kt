package app.bookaspace.bookings

import app.bookaspace.json.AppJson
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.testing.BookingTimes
import app.bookaspace.testing.TestTenant
import app.bookaspace.testing.bookingsOver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The booking rules of [TenantBookings] against TiDB, without the API in front: that a facility is never booked twice, even by requests at the same
 * moment, that a batch is made whole or not at all, and that the outbox messages that tell people are written with the change and only with it.
 */
class DatabaseBookingServiceTests {
    /** Hours after midnight, Singapore time, a number of days from now. */
    private fun at(hours: Double, days: Int = 10): Instant = BookingTimes.midnight(days).plusNanos((hours * 3_600_000_000_000.0).toLong()).toInstant()

    private fun notThere(from: Double, to: Double) = NewSlot(UUID.randomUUID(), at(from), at(to))

    private val details = BookingDetails("Design review", "Bring water", "Sam Lee", "6598765432")

    private class Setup(val tenant: TestTenant, val bookings: TenantBookings, val booker: Member, val colleague: Member, val leaver: Member, val alpha: UUID, val facilities: Map<String, UUID>) {
        suspend fun storedCount(): Int = tenant.repos.bookings.countActive(tenant.tenantId).toInt()

        suspend fun row(id: UUID): Booking = tenant.repos.bookings.find(tenant.tenantId, id)!!

        /** The messages written to tell people, oldest first. */
        suspend fun outbox(): List<Pair<OutboxMessage, TelegramBookingPayload>> = tenant.repos.outbox.forTenant(tenant.tenantId).map { it to AppJson.decodeFromString<TelegramBookingPayload>(it.payloadText) }
    }

    private fun Setup.slot(facility: String, from: Double, to: Double, days: Int = 10) = NewSlot(facilities.getValue(facility), at(from, days), at(to, days))

    private suspend fun Setup.make(vararg slots: NewSlot, by: Member = booker, with: BookingDetails = details, over: TenantBookings = bookings): TenantCreateResult = over.create(tenant.tenantId, by, with, slots.toList())

    private suspend fun setUp(timeZone: String = "Asia/Singapore"): Setup {
        val tenant = TestTenant.create(timeZone)
        val alpha = tenant.addTeam("Design team")
        val bravo = tenant.addTeam("Support team")
        val booker = tenant.addMember("Sam Lee", "+6591000001", alpha)
        val colleague = tenant.addMember("Alex Kim", "+6591000002", bravo)
        val leaver = tenant.addMember("Jo Tan", "+6591000003", alpha, status = MemberStatus.Removed)
        val facilities = listOf("Eiger", "Field", "Gym").associateWith { tenant.addFacility(it, all = true) }

        return Setup(
            tenant,
            bookingsOver(tenant.newClient()),
            tenant.repos.members.find(booker)!!,
            tenant.repos.members.find(colleague)!!,
            tenant.repos.members.find(leaver)!!,
            alpha,
            facilities,
        )
    }

    @Test
    fun `A booking is stored with who made it, their team and the contact`() = runBlocking {
        val setup = setUp()

        val result = setup.make(setup.slot("Field", 8.0, 10.0))

        assertTrue(result.succeeded)
        val row = setup.row(result.created.single().id)
        assertEquals(setup.booker.id, row.bookedByMemberId)
        assertEquals(setup.alpha, row.teamId)
        assertEquals("Sam Lee", row.contactName)
        assertEquals("6598765432", row.contactPhone)
        assertEquals(1, row.revision)
        assertNull(row.batchId)
        assertEquals(at(8.0), row.startsAt)
    }

    @Test
    fun `Bookings made together share a batch`(): Unit = runBlocking {
        val setup = setUp()

        val result = setup.make(setup.slot("Field", 8.0, 10.0, days = 10), setup.slot("Field", 8.0, 10.0, days = 11), setup.slot("Gym", 8.0, 10.0, days = 12))

        val batches = result.created.map { setup.row(it.id).batchId }.distinct()
        assertEquals(1, batches.size)
        assertNotNull(batches[0])
    }

    @Test
    fun `A clash with a booking that is there is reported and nothing is stored`() = runBlocking {
        val setup = setUp()
        val existing = setup.make(setup.slot("Field", 9.0, 11.0)).created.single()

        val result = setup.make(setup.slot("Gym", 8.0, 10.0), setup.slot("Field", 10.0, 12.0))

        assertEquals(listOf(BookingConflict(1, existing.id, null)), result.conflicts)
        assertEquals(1, setup.storedCount())
    }

    @Test
    fun `A clash within the batch is reported against the earlier slot`() = runBlocking {
        val setup = setUp()

        val result = setup.make(setup.slot("Field", 8.0, 10.0), setup.slot("Field", 9.0, 11.0))

        assertEquals(listOf(BookingConflict(1, null, 0)), result.conflicts)
        assertEquals(0, setup.storedCount())
    }

    @Test
    fun `Bookings that only touch do not clash`() = runBlocking {
        val setup = setUp()
        setup.make(setup.slot("Field", 8.0, 10.0))

        val result = setup.make(setup.slot("Field", 10.0, 12.0), setup.slot("Field", 6.0, 8.0))

        assertTrue(result.succeeded)
        assertEquals(3, setup.storedCount())
    }

    @Test
    fun `Another tenant's bookings of a facility with the same name do not clash or show`() = runBlocking {
        val setup = setUp()
        val other = setUp()
        other.make(other.slot("Field", 8.0, 10.0))

        val result = setup.make(setup.slot("Field", 8.0, 10.0))

        assertTrue(result.succeeded)
        assertEquals(1, setup.bookings.listAll(setup.tenant.tenantId, null, null).size)
    }

    @Test
    fun `A cancelled booking is kept but no longer listed or in the way`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()

        assertTrue(setup.bookings.cancel(setup.tenant.tenantId, setup.colleague, booking.id))

        val row = setup.row(booking.id)
        assertNotNull(row.cancelledAt)
        assertEquals(setup.colleague.id, row.cancelledByMemberId)
        assertEquals(setup.booker.id, row.bookedByMemberId)
        assertEquals(2, row.revision)
        assertTrue(setup.bookings.listAll(setup.tenant.tenantId, null, null).isEmpty())
        assertNull(setup.bookings.find(setup.tenant.tenantId, booking.id))
        assertTrue(setup.make(setup.slot("Field", 8.0, 10.0)).succeeded)
    }

    @Test
    fun `Cancelling a booking twice changes nothing the second time`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()
        setup.bookings.cancel(setup.tenant.tenantId, setup.colleague, booking.id)
        val first = setup.row(booking.id)

        assertFalse(setup.bookings.cancel(setup.tenant.tenantId, setup.booker, booking.id))

        assertEquals(first, setup.row(booking.id))
    }

    @Test
    fun `Updating a booking keeps who made it and records who changed it`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()

        val result = setup.bookings.update(setup.tenant.tenantId, setup.colleague, booking.id, BookingDetails("Renamed", null, "Alex Kim", null), null, null)

        assertNotNull(result.updated)
        assertEquals(setup.booker.id, result.updated.bookedByMemberId)
        val row = setup.row(booking.id)
        assertEquals(setup.booker.id, row.bookedByMemberId)
        assertEquals(setup.alpha, row.teamId)
        assertEquals(setup.colleague.id, row.updatedByMemberId)
        assertEquals("Renamed", row.title)
        assertEquals("Alex Kim", row.contactName)
        assertEquals(2, row.revision)
        assertTrue(row.createdAt <= row.updatedAt)
    }

    @Test
    fun `A booking cannot move onto another`() = runBlocking {
        val setup = setUp()
        val (booking, other) = setup.make(setup.slot("Field", 8.0, 10.0), setup.slot("Field", 12.0, 14.0)).created

        val result = setup.bookings.update(setup.tenant.tenantId, setup.booker, booking.id, details, at(9.0), at(13.0))

        assertNull(result.updated)
        assertEquals(other.id, result.clashesWith)
        assertEquals(at(8.0), setup.row(booking.id).startsAt)
        assertEquals(1, setup.row(booking.id).revision)
    }

    @Test
    fun `A booking can move within its own slot`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()

        val result = setup.bookings.update(setup.tenant.tenantId, setup.booker, booking.id, details, at(9.0), at(11.0))

        assertNotNull(result.updated)
        assertEquals(at(9.0), setup.row(booking.id).startsAt)
    }

    @Test
    fun `A move onto the exact time of another booking is refused`() = runBlocking {
        val setup = setUp()
        val (booking, other) = setup.make(setup.slot("Field", 8.0, 10.0), setup.slot("Field", 12.0, 14.0)).created

        val result = setup.bookings.update(setup.tenant.tenantId, setup.booker, booking.id, details, at(12.0), at(14.0))

        assertNull(result.updated)
        assertEquals(other.id, result.clashesWith)
    }

    @Test
    fun `Updating a cancelled or missing booking finds nothing`(): Unit = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()
        setup.bookings.cancel(setup.tenant.tenantId, setup.booker, booking.id)

        assertTrue(setup.bookings.update(setup.tenant.tenantId, setup.booker, booking.id, details, null, null).notFound)
        assertTrue(setup.bookings.update(setup.tenant.tenantId, setup.booker, UUID.randomUUID(), details, null, null).notFound)
    }

    @Test
    fun `A batch that fails part way stores none and lets go of the facility`() = runBlocking {
        val setup = setUp()

        // The database refuses the third, a facility that is not there, after the first two were written
        assertFailsWith<Exception> { setup.make(setup.slot("Field", 8.0, 10.0), setup.slot("Field", 10.0, 12.0), notThere(12.0, 14.0)) }

        assertEquals(0, setup.storedCount())

        // Another request for the facility isn't left waiting for a lock the failure still holds
        val next = withTimeout(10_000) { setup.make(setup.slot("Field", 8.0, 10.0)) }
        assertTrue(next.succeeded)
    }

    @Test
    fun `A booking writes a message to tell people about it`() = runBlocking {
        val setup = setUp()

        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()

        val (message, payload) = setup.outbox().single()
        assertEquals(TelegramBookingPayload.TYPE, message.type)
        assertEquals(OutboxStatus.Pending, message.status)
        assertEquals(BookingChange.Created, payload.change)
        assertEquals(listOf(booking.id), payload.bookingIds)
        assertEquals(setup.booker.id, payload.actorMemberId)
    }

    @Test
    fun `Bookings made together write one message between them`() = runBlocking {
        val setup = setUp()

        val bookings = setup.make(setup.slot("Field", 8.0, 10.0, days = 10), setup.slot("Field", 8.0, 10.0, days = 11), setup.slot("Gym", 8.0, 10.0, days = 12)).created

        val (_, payload) = setup.outbox().single()
        assertEquals(bookings.map { it.id }.toSet(), payload.bookingIds.toSet())
        assertEquals(3, payload.bookingIds.size)
    }

    @Test
    fun `Nobody is told about a booking that was not made`() = runBlocking {
        val setup = setUp()
        setup.make(setup.slot("Field", 8.0, 10.0))

        setup.make(setup.slot("Field", 9.0, 11.0))
        assertFailsWith<Exception> { setup.make(setup.slot("Field", 12.0, 13.0), notThere(14.0, 16.0)) }

        // Only the first, which was made
        assertEquals(1, setup.outbox().size)
    }

    @Test
    fun `An update writes a message that says where it was only when it moved`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()

        setup.bookings.update(setup.tenant.tenantId, setup.colleague, booking.id, details.copy(title = "Renamed"), null, null)
        setup.bookings.update(setup.tenant.tenantId, setup.colleague, booking.id, details, at(12.0), at(14.0))

        val outbox = setup.outbox()
        assertEquals(3, outbox.size)
        assertEquals(BookingChange.Updated, outbox[1].second.change)
        assertEquals(setup.colleague.id, outbox[1].second.actorMemberId)
        assertNull(outbox[1].second.previousStartUtc)
        assertEquals(at(8.0), outbox[2].second.previousStartUtc)
        assertEquals(at(10.0), outbox[2].second.previousEndUtc)
    }

    @Test
    fun `A clash on update writes nothing`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0), setup.slot("Field", 12.0, 14.0)).created.first()

        setup.bookings.update(setup.tenant.tenantId, setup.booker, booking.id, details, at(12.0), at(14.0))

        assertEquals(1, setup.outbox().size)
    }

    @Test
    fun `Cancelling writes a message once`() = runBlocking {
        val setup = setUp()
        val booking = setup.make(setup.slot("Field", 8.0, 10.0)).created.single()

        setup.bookings.cancel(setup.tenant.tenantId, setup.colleague, booking.id)
        setup.bookings.cancel(setup.tenant.tenantId, setup.colleague, booking.id)

        val outbox = setup.outbox()
        assertEquals(2, outbox.size)
        assertEquals(BookingChange.Cancelled, outbox[1].second.change)
        assertEquals(setup.colleague.id, outbox[1].second.actorMemberId)
        assertEquals(listOf(booking.id), outbox[1].second.bookingIds)
    }

    @Test
    fun `The dispatcher is woken when a booking is saved and not when it is not`() = runBlocking {
        val setup = setUp()
        val signal = OutboxSignal()
        val bookings = bookingsOver(setup.tenant.newClient(), signal)
        suspend fun woken(): Boolean {
            val started = Instant.now()
            signal.await(Duration.ofSeconds(1))
            return Duration.between(started, Instant.now()) < Duration.ofMillis(500)
        }

        setup.make(setup.slot("Field", 8.0, 10.0), over = bookings)
        assertTrue(woken())

        val clash = setup.make(setup.slot("Field", 9.0, 11.0), over = bookings)
        assertFalse(clash.succeeded)
        assertFalse(woken())
    }

    @Test
    fun `Requests at the same moment for one slot book it once`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()

        for (round in 0 until 5) {
            val day = 20 + round
            val results = runTogether(8) { i -> setup.make(setup.slot("Field", 8.0, 10.0, day), by = if (i % 2 == 0) setup.booker else setup.colleague, over = bookingsOver(client)) }

            assertEquals(1, results.count { it.succeeded })
            val start = at(8.0, day)
            assertEquals(1, setup.bookings.listAll(setup.tenant.tenantId, null, null).count { it.startsAt == start })
        }
    }

    @Test
    fun `Requests at the same moment for overlapping slots never leave two that overlap`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()

        // Each starts half an hour after the last and lasts two hours, so neighbours clash, and every other does
        runTogether(10) { i -> setup.make(setup.slot("Field", 6 + i * 0.5, 8 + i * 0.5), over = bookingsOver(client)) }

        val stored = setup.bookings.listAll(setup.tenant.tenantId, null, null)
        assertTrue(stored.isNotEmpty())
        assertNoOverlaps(stored)
    }

    @Test
    fun `Batches over the same facilities at the same moment all finish`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()

        // Some ask for the facilities one way round and some the other, which would deadlock if they were
        // locked in the order asked for rather than in an order that is the same for everyone
        val results = runTogether(8) { i ->
            val (first, second) = if (i % 2 == 0) "Eiger" to "Gym" else "Gym" to "Eiger"
            setup.make(setup.slot(first, 8.0, 10.0, 30 + i), setup.slot(second, 8.0, 10.0, 30 + i), setup.slot(first, 12.0, 14.0, 30 + i), over = bookingsOver(client))
        }

        assertTrue(results.all { it.succeeded })
        assertEquals(24, setup.storedCount())
    }

    @Test
    fun `Moving bookings and making them at the same moment never leaves two that overlap`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()
        val existing = setup.make(*(0 until 4).map { setup.slot("Field", 6.0 + it * 4, 8.0 + it * 4) }.toTypedArray()).created

        // Four move to the same slot and four more ask for it. Whichever wins, only one has it
        runTogether(8) { i ->
            val engine = bookingsOver(client)
            if (i < 4) {
                val moved = engine.update(setup.tenant.tenantId, setup.booker, existing[i].id, details, at(30.0), at(32.0))
                TenantCreateResult(emptyList(), if (moved.updated == null) listOf(BookingConflict(0, moved.clashesWith, null)) else emptyList())
            } else {
                setup.make(setup.slot("Field", 30.0, 32.0), by = setup.colleague, over = engine)
            }
        }

        val stored = setup.bookings.listAll(setup.tenant.tenantId, null, null)
        assertEquals(1, stored.count { it.startsAt == at(30.0) })
        assertNoOverlaps(stored)
    }

    private fun assertNoOverlaps(stored: List<Booking>) {
        for (i in stored.indices) {
            for (j in i + 1 until stored.size) {
                assertFalse(stored[i].overlaps(stored[j].facilityId, stored[j].startsAt, stored[j].endsAt))
            }
        }
    }

    /**
     * Runs the calls together, each as a request of its own would, on separate connections and with nothing carried over from the
     * test, then waits for them. Fails if they don't all finish, which is what a deadlock looks like.
     */
    private suspend fun <T> runTogether(count: Int, call: suspend (Int) -> T): List<T> = coroutineScope {
        val start = CompletableDeferred<Unit>()
        val tasks = (0 until count).map { i ->
            async(Dispatchers.Default) {
                start.await()
                call(i)
            }
        }

        start.complete(Unit)
        withTimeout(60_000) { tasks.awaitAll() }
    }
}
