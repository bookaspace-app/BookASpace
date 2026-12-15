package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.data.entities.Booking as DataBooking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.entities.OutboxMessages
import app.bookaspace.fbs.data.entities.OutboxStatus
import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.json.Payloads
import app.bookaspace.fbs.outbox.BookingChange
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.TelegramBookingPayload
import app.bookaspace.fbs.testing.BookingTimes
import app.bookaspace.fbs.testing.TestTenant
import app.bookaspace.fbs.testing.bookingServiceFor
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * The booking rules against TiDB, without the API in front: that a facility is never booked twice, even by
 * requests at the same moment, and that a batch is made whole or not at all.
 */
class DatabaseBookingServiceTests {
    /** Hours after midnight, Singapore time, ten days from now. */
    private fun at(hours: Double, days: Int = 10): OffsetDateTime = BookingTimes.midnight(days).plusNanos((hours * 3_600_000_000_000.0).toLong())

    private fun newBooking(facility: String, from: Double, to: Double, phone: String = BOOKER_PHONE, days: Int = 10) =
        Booking(
            facilityName = facility,
            startDateTime = at(from, days),
            endDateTime = at(to, days),
            conduct = "Section training",
            description = "Bring water",
            pocName = "CPT Booker",
            pocPhone = "6598765432",
            userPhone = phone,
        )

    private class Setup(val tenant: TestTenant, val service: DatabaseBookingService, val booker: UUID, val colleague: UUID, val leaver: UUID, val alpha: UUID) {
        suspend fun storedCount(): Int = tenant.db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ?", tenant.tenantId).toInt()

        suspend fun row(id: UUID): DataBooking = tenant.db.find(Bookings, id)!!

        /** The messages written to tell people, oldest first. */
        suspend fun outbox(): List<Pair<OutboxMessage, TelegramBookingPayload>> =
            tenant.db.select(OutboxMessages, "WHERE TenantId = ? ORDER BY CreatedAt", tenant.tenantId).map { it to Payloads.decode<TelegramBookingPayload>(it.payload) }
    }

    private suspend fun setUp(timeZone: String = "Asia/Singapore"): Setup {
        val tenant = TestTenant.create(timeZone)
        val alpha = tenant.addUnit("Alpha")
        val bravo = tenant.addUnit("Bravo")
        val booker = tenant.addMember("CPT Booker", "+$BOOKER_PHONE", alpha)
        val colleague = tenant.addMember("LTA Colleague", "+$COLLEAGUE_PHONE", bravo)
        val leaver = tenant.addMember("PTE Leaver", "+$LEAVER_PHONE", alpha, status = MemberStatus.Removed)
        tenant.addFacility("Eiger", all = true)
        tenant.addFacility("Field", all = true)
        tenant.addFacility("Gym", all = true)

        return Setup(tenant, tenant.bookingServiceFor(tenant.newClient()), booker, colleague, leaver, alpha)
    }

    @Test
    fun `A booking is stored with who made it, their unit and the point of contact`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)

        val result = setup.service.create(listOf(booking))

        assertTrue(result.succeeded)
        assertNotEquals(UUID(0, 0), booking.id)
        val row = setup.row(booking.id)
        assertEquals(setup.booker, row.bookedByMemberId)
        assertEquals(setup.alpha, row.unitId)
        assertEquals("CPT Booker", row.pocName)
        assertEquals("6598765432", row.pocPhone)
        assertEquals(1, row.revision)
        assertNull(row.batchId)
        assertEquals(at(8.0).toInstant(), row.startUtc)
    }

    @Test
    fun `Bookings are listed the way the API shows them, in the tenant's time zone`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))

        val listed = setup.service.list().single()

        assertEquals(booking.id, listed.id)
        assertEquals("Field", listed.facilityName)
        assertEquals(BOOKER_PHONE, listed.userPhone)
        assertEquals(at(8.0).toInstant(), listed.startDateTime!!.toInstant())
        assertEquals(BookingTimes.SINGAPORE, listed.startDateTime!!.offset)
    }

    @Test
    fun `A time zone that is not known shows times in UTC`() = runBlocking {
        val setup = setUp(timeZone = "Not/AZone")
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        val listed = setup.service.list().single()

        assertEquals(ZoneOffset.UTC, listed.startDateTime!!.offset)
        assertEquals(at(8.0).toInstant(), listed.startDateTime!!.toInstant())
    }

    @Test
    fun `Bookings made together share a batch`(): Unit = runBlocking {
        val setup = setUp()
        val bookings = listOf(newBooking("Field", 8.0, 10.0, days = 10), newBooking("Field", 8.0, 10.0, days = 11), newBooking("Gym", 8.0, 10.0, days = 12))

        setup.service.create(bookings)

        val batches = bookings.map { setup.row(it.id).batchId }.distinct()
        assertEquals(1, batches.size)
        assertNotNull(batches[0])
    }

    @Test
    fun `A clash with a booking that is there is reported and nothing is stored`() = runBlocking {
        val setup = setUp()
        val existing = newBooking("Field", 9.0, 11.0)
        setup.service.create(listOf(existing))

        val result = setup.service.create(listOf(newBooking("Gym", 8.0, 10.0), newBooking("Field", 10.0, 12.0)))

        assertEquals(listOf(BookingConflict(1, existing.id, null)), result.conflicts)
        assertEquals(1, setup.storedCount())
    }

    @Test
    fun `A clash within the batch is reported against the earlier slot`() = runBlocking {
        val setup = setUp()

        val result = setup.service.create(listOf(newBooking("Field", 8.0, 10.0), newBooking("Field", 9.0, 11.0)))

        assertEquals(listOf(BookingConflict(1, null, 0)), result.conflicts)
        assertEquals(0, setup.storedCount())
    }

    @Test
    fun `Bookings that only touch do not clash`() = runBlocking {
        val setup = setUp()
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        val result = setup.service.create(listOf(newBooking("Field", 10.0, 12.0), newBooking("Field", 6.0, 8.0)))

        assertTrue(result.succeeded)
        assertEquals(3, setup.storedCount())
    }

    @Test
    fun `Another tenant's bookings of a facility with the same name do not clash or show`() = runBlocking {
        val setup = setUp()
        val other = setUp()
        other.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        val result = setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))

        assertTrue(result.succeeded)
        assertEquals(1, setup.service.list().size)
    }

    @Test
    fun `A cancelled booking is kept but no longer listed or in the way`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))

        setup.service.delete(booking.id, COLLEAGUE_PHONE)

        val row = setup.row(booking.id)
        assertNotNull(row.cancelledAt)
        assertEquals(setup.colleague, row.cancelledByMemberId)
        assertEquals(setup.booker, row.bookedByMemberId)
        assertEquals(2, row.revision)
        assertTrue(setup.service.list().isEmpty())
        assertNull(setup.service.find(booking.id))
        assertTrue(setup.service.create(listOf(newBooking("Field", 8.0, 10.0))).succeeded)
    }

    @Test
    fun `Cancelling a booking twice changes nothing the second time`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.service.delete(booking.id, COLLEAGUE_PHONE)
        val first = setup.row(booking.id)

        setup.service.delete(booking.id, BOOKER_PHONE)

        val second = setup.row(booking.id)
        assertEquals(setup.colleague, second.cancelledByMemberId)
        assertEquals(first.revision, second.revision)
    }

    @Test
    fun `Updating a booking keeps who made it and records who changed it`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        val changes = newBooking("Field", 8.0, 10.0)
        changes.id = booking.id
        changes.conduct = "Renamed"
        changes.pocName = "LTA Colleague"
        changes.userPhone = COLLEAGUE_PHONE

        val result = setup.service.update(changes, COLLEAGUE_PHONE, checkForClash = false)

        assertNotNull(result.updated)
        assertEquals(BOOKER_PHONE, result.updated.userPhone)
        val row = setup.row(booking.id)
        assertEquals(setup.booker, row.bookedByMemberId)
        assertEquals(setup.alpha, row.unitId)
        assertEquals(setup.colleague, row.updatedByMemberId)
        assertEquals("Renamed", row.conduct)
        assertEquals("LTA Colleague", row.pocName)
        assertEquals(2, row.revision)
        assertTrue(row.createdAt <= row.updatedAt)
    }

    @Test
    fun `A booking cannot move onto another`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        val other = newBooking("Field", 12.0, 14.0)
        setup.service.create(listOf(booking, other))
        val move = newBooking("Field", 9.0, 13.0)
        move.id = booking.id

        val result = setup.service.update(move, BOOKER_PHONE, checkForClash = true)

        assertNull(result.updated)
        assertEquals(other.id, result.clashesWith)
        assertEquals(at(8.0).toInstant(), setup.row(booking.id).startUtc)
        assertEquals(1, setup.row(booking.id).revision)
    }

    @Test
    fun `A booking can move within its own slot`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        val move = newBooking("Field", 9.0, 11.0)
        move.id = booking.id

        val result = setup.service.update(move, BOOKER_PHONE, checkForClash = true)

        assertNotNull(result.updated)
        assertEquals(at(9.0).toInstant(), setup.row(booking.id).startUtc)
    }

    @Test
    fun `A move is checked for clashes even when the caller said it was not`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        val other = newBooking("Field", 12.0, 14.0)
        setup.service.create(listOf(booking, other))
        val move = newBooking("Field", 12.0, 14.0)
        move.id = booking.id

        val result = setup.service.update(move, BOOKER_PHONE, checkForClash = false)

        assertNull(result.updated)
        assertEquals(other.id, result.clashesWith)
    }

    @Test
    fun `Updating a cancelled or missing booking fails`(): Unit = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.service.delete(booking.id, BOOKER_PHONE)
        booking.conduct = "Too late"

        // The C# KeyNotFoundException
        assertFailsWith<NoSuchElementException> { setup.service.update(booking, BOOKER_PHONE, checkForClash = false) }
        booking.id = UUID.randomUUID()
        assertFailsWith<NoSuchElementException> { setup.service.update(booking, BOOKER_PHONE, checkForClash = false) }
    }

    @Test
    fun `A booking by someone who has left is still listed with their number`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        setup.tenant.db.execute("UPDATE Booking SET BookedByMemberId = ? WHERE Id = ?", setup.leaver, booking.id)

        val listed = setup.service.list().single()

        assertEquals(LEAVER_PHONE, listed.userPhone)
    }

    @Test
    fun `What a booking holds is limited to what the columns do`() = runBlocking {
        val setup = setUp()

        assertTrue(setup.service.canStore(newBooking("Field", 8.0, 10.0)))
        assertFalse(setup.service.canStore(Booking(conduct = "a".repeat(201))))
        assertFalse(setup.service.canStore(Booking(description = "a".repeat(2001))))
        assertTrue(setup.service.canStore(Booking(description = "a".repeat(2000))))
        assertFalse(setup.service.canStore(Booking(pocName = "a".repeat(201))))
        assertFalse(setup.service.canStore(Booking(pocPhone = "1".repeat(33))))
    }

    @Test
    fun `A batch that fails part way stores none and lets go of the facility`() = runBlocking {
        val setup = setUp()
        val tooLong = newBooking("Field", 12.0, 14.0)
        tooLong.conduct = "a".repeat(500)

        // The database refuses the third, after the first two were written
        assertFailsWith<Exception> { setup.service.create(listOf(newBooking("Field", 8.0, 10.0), newBooking("Field", 10.0, 12.0), tooLong)) }

        assertEquals(0, setup.storedCount())
        // Another request for the facility isn't left waiting for a lock the failure still holds
        val next = withTimeout(10_000) { setup.service.create(listOf(newBooking("Field", 8.0, 10.0))) }
        assertTrue(next.succeeded)
    }

    @Test
    fun `A booking writes a message to tell people about it`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)

        setup.service.create(listOf(booking))

        val (message, payload) = setup.outbox().single()
        assertEquals(TelegramBookingPayload.TYPE, message.type)
        assertEquals(OutboxStatus.Pending, message.status)
        assertEquals(BookingChange.Created, payload.change)
        assertEquals(listOf(booking.id), payload.bookingIds)
        assertEquals(setup.booker, payload.actorMemberId)
    }

    @Test
    fun `Bookings made together write one message between them`() = runBlocking {
        val setup = setUp()
        val bookings = listOf(newBooking("Field", 8.0, 10.0, days = 10), newBooking("Field", 8.0, 10.0, days = 11), newBooking("Gym", 8.0, 10.0, days = 12))

        setup.service.create(bookings)

        val (_, payload) = setup.outbox().single()
        assertEquals(bookings.map { it.id }.toSet(), payload.bookingIds.toSet())
        assertEquals(3, payload.bookingIds.size)
    }

    @Test
    fun `Nobody is told about a booking that was not made`() = runBlocking {
        val setup = setUp()
        setup.service.create(listOf(newBooking("Field", 8.0, 10.0)))
        val tooLong = newBooking("Field", 14.0, 16.0)
        tooLong.conduct = "a".repeat(500)

        setup.service.create(listOf(newBooking("Field", 9.0, 11.0)))
        assertFailsWith<Exception> { setup.service.create(listOf(newBooking("Field", 12.0, 13.0), tooLong)) }

        // Only the first, which was made
        assertEquals(1, setup.outbox().size)
    }

    @Test
    fun `An update writes a message that says where it was only when it moved`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))
        val rename = newBooking("Field", 8.0, 10.0)
        rename.id = booking.id
        rename.conduct = "Renamed"
        val move = newBooking("Field", 12.0, 14.0)
        move.id = booking.id

        setup.service.update(rename, COLLEAGUE_PHONE, checkForClash = false)
        setup.service.update(move, COLLEAGUE_PHONE, checkForClash = true)

        val outbox = setup.outbox()
        assertEquals(3, outbox.size)
        assertEquals(BookingChange.Updated, outbox[1].second.change)
        assertEquals(setup.colleague, outbox[1].second.actorMemberId)
        assertNull(outbox[1].second.previousStartUtc)
        assertEquals(at(8.0).toInstant(), outbox[2].second.previousStartUtc)
        assertEquals(at(10.0).toInstant(), outbox[2].second.previousEndUtc)
    }

    @Test
    fun `A clash on update writes nothing`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking, newBooking("Field", 12.0, 14.0)))
        val move = newBooking("Field", 12.0, 14.0)
        move.id = booking.id

        setup.service.update(move, BOOKER_PHONE, checkForClash = true)

        assertEquals(1, setup.outbox().size)
    }

    @Test
    fun `Cancelling writes a message once`() = runBlocking {
        val setup = setUp()
        val booking = newBooking("Field", 8.0, 10.0)
        setup.service.create(listOf(booking))

        setup.service.delete(booking.id, COLLEAGUE_PHONE)
        setup.service.delete(booking.id, COLLEAGUE_PHONE)

        val outbox = setup.outbox()
        assertEquals(2, outbox.size)
        assertEquals(BookingChange.Cancelled, outbox[1].second.change)
        assertEquals(setup.colleague, outbox[1].second.actorMemberId)
        assertEquals(listOf(booking.id), outbox[1].second.bookingIds)
    }

    @Test
    fun `The dispatcher is woken when a booking is saved and not when it is not`() = runBlocking {
        val setup = setUp()
        val signal = OutboxSignal()
        val service = setup.tenant.bookingServiceFor(setup.tenant.newClient(), signal)
        suspend fun woken(): Boolean {
            val started = Instant.now()
            signal.await(Duration.ofSeconds(1))
            return Duration.between(started, Instant.now()) < Duration.ofMillis(500)
        }

        service.create(listOf(newBooking("Field", 8.0, 10.0)))
        assertTrue(woken())

        val clash = service.create(listOf(newBooking("Field", 9.0, 11.0)))
        assertFalse(clash.succeeded)
        assertFalse(woken())
    }

    @Test
    fun `Requests at the same moment for one slot book it once`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()

        for (round in 0 until 5) {
            val day = 20 + round
            val results = runTogether(8) { i ->
                setup.tenant.bookingServiceFor(client).create(listOf(newBooking("Field", 8.0, 10.0, if (i % 2 == 0) BOOKER_PHONE else COLLEAGUE_PHONE, day)))
            }

            assertEquals(1, results.count { it.succeeded })
            val start = at(8.0, day).toInstant()
            assertEquals(1L, setup.tenant.db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ? AND StartUtc = ?", setup.tenant.tenantId, start))
        }
    }

    @Test
    fun `Requests at the same moment for overlapping slots never leave two that overlap`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()

        // Each starts half an hour after the last and lasts two hours, so neighbours clash, and every other does
        runTogether(10) { i -> setup.tenant.bookingServiceFor(client).create(listOf(newBooking("Field", 6 + i * 0.5, 8 + i * 0.5))) }

        val stored = setup.service.list()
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
            setup.tenant.bookingServiceFor(client)
                .create(listOf(newBooking(first, 8.0, 10.0, days = 30 + i), newBooking(second, 8.0, 10.0, days = 30 + i), newBooking(first, 12.0, 14.0, days = 30 + i)))
        }

        assertTrue(results.all { it.succeeded })
        assertEquals(24, setup.storedCount())
    }

    @Test
    fun `Moving bookings and making them at the same moment never leaves two that overlap`() = runBlocking {
        val setup = setUp()
        val client = setup.tenant.newClient()
        val existing = (0 until 4).map { newBooking("Field", 6.0 + it * 4, 8.0 + it * 4) }
        setup.service.create(existing)

        // Four move to the same slot and four more ask for it. Whichever wins, only one has it
        runTogether(8) { i ->
            val service = setup.tenant.bookingServiceFor(client)
            if (i < 4) {
                val move = newBooking("Field", 30.0, 32.0)
                move.id = existing[i].id
                val moved = service.update(move, BOOKER_PHONE, checkForClash = true)
                CreateResult(if (moved.updated == null) listOf(BookingConflict(0, moved.clashesWith, null)) else emptyList())
            } else {
                service.create(listOf(newBooking("Field", 30.0, 32.0, COLLEAGUE_PHONE)))
            }
        }

        val stored = setup.service.list()
        assertEquals(1, stored.count { it.startDateTime!!.toInstant() == at(30.0).toInstant() })
        assertNoOverlaps(stored)
    }

    private fun assertNoOverlaps(stored: List<Booking>) {
        for (i in stored.indices) {
            for (j in i + 1 until stored.size) {
                assertFalse(BookingOverlaps.overlap(stored[i], stored[j]))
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

    private companion object {
        const val BOOKER_PHONE = "6591000001"
        const val COLLEAGUE_PHONE = "6591000002"
        const val LEAVER_PHONE = "6591000003"
    }
}
