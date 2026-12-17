package app.bookaspace.outbox

import app.bookaspace.data.Database
import app.bookaspace.data.entities.OutboxMessage
import app.bookaspace.data.legacy.OutboxMessages
import app.bookaspace.data.entities.OutboxStatus
import app.bookaspace.data.entities.TenantStatus
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.MetricsRecorder
import app.bookaspace.testing.TestTenant
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

/**
 * The outbox against TiDB: that a message is handled once, however many dispatchers there are, that
 * failures are tried again later and eventually given up on, and that one that runs out of time can't
 * undo the one that took over.
 */
class OutboxDispatcherTests {
    private val type = "test.message"

    @Serializable
    private class Note(val note: String)

    private inner class Handler : OutboxHandler {
        override val type: String get() = this@OutboxDispatcherTests.type

        val handled = ConcurrentLinkedQueue<UUID>()

        @Volatile
        var action: suspend (app.bookaspace.outbox.OutboxMessage) -> Unit = {}

        override suspend fun handle(message: app.bookaspace.outbox.OutboxMessage) {
            handled.add(message.id)
            action(message)
        }
    }

    // Each dispatcher has a client of its own, as another instance of the API would have
    private val clients = mutableListOf<Database>()

    @AfterTest
    fun closeClients() {
        clients.forEach { it.close() }
        clients.clear()
    }

    private inner class Setup(val tenant: TestTenant, val handler: Handler) {
        val db: Database get() = tenant.db

        /** A dispatcher of its own, with a database client of its own, as another instance of the API would have. */
        suspend fun dispatcher(
            handler: OutboxHandler = this.handler,
            metrics: BookASpaceMetrics = BookASpaceMetrics.noop(),
            configure: (OutboxOptions) -> OutboxOptions = { it },
        ): OutboxDispatcher {
            val options =
                configure(
                    OutboxOptions(
                        tenantId = tenant.tenantId,
                        maxAttempts = 3,
                        batchSize = 7,
                        pollInterval = Duration.ofMinutes(1),
                    ),
                )
            return OutboxDispatcher(newClient(), listOf(handler), OutboxSignal(), options, metrics)
        }

        suspend fun newClient(): Database = tenant.newClient().also { clients += it }

        suspend fun enqueue(type: String = this@OutboxDispatcherTests.type, tenantId: UUID? = null): UUID =
            OutboxWriter(db).enqueue(tenantId ?: tenant.tenantId, type, Note("hello"))

        suspend fun row(id: UUID): OutboxMessage = db.selectOne(OutboxMessages, "WHERE Id = ?", id)!!

        suspend fun makeDue(id: UUID) {
            db.execute("UPDATE OutboxMessage SET NextAttemptAt = ? WHERE Id = ?", Instant.now().minus(Duration.ofMinutes(1)), id)
        }

        suspend fun setStatus(status: TenantStatus) {
            db.execute("UPDATE Tenant SET Status = ? WHERE Id = ?", status, tenant.tenantId)
        }
    }

    private suspend fun setUp() = Setup(TestTenant.create(), Handler())

    @Test
    fun `A message is handled once and marked done`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        val dispatcher = setup.dispatcher()

        val handled = dispatcher.processDue()
        val again = dispatcher.processDue()

        assertEquals(1, handled)
        assertEquals(0, again)
        assertEquals(listOf(id), setup.handler.handled.toList())
        val row = setup.row(id)
        assertEquals(OutboxStatus.Done, row.status)
        assertEquals(1, row.attempts)
        assertNotNull(row.completedAt)
        assertNull(row.lockedBy)
        assertTrue(row.payload.contains("hello"))
    }

    @Test
    fun `A message that fails is tried again later and each time later than the last`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        val dispatcher = setup.dispatcher()
        var fail = true
        setup.handler.action = { if (fail) throw IllegalStateException("Telegram is down") }

        val before = Instant.now()
        dispatcher.processDue()
        val first = setup.row(id)
        setup.makeDue(id)
        dispatcher.processDue()
        val second = setup.row(id)

        assertEquals(OutboxStatus.Pending, first.status)
        assertEquals(1, first.attempts)
        assertTrue(first.lastError!!.contains("Telegram is down"))
        assertBetween(Duration.ofSeconds(4), Duration.between(before, first.nextAttemptAt), Duration.ofSeconds(30))
        assertEquals(2, second.attempts)
        assertTrue(Duration.between(Instant.now(), second.nextAttemptAt) > Duration.ofSeconds(8))
        // Not due yet, so not tried again straight away
        assertEquals(0, dispatcher.processDue())

        fail = false
        setup.makeDue(id)
        dispatcher.processDue()
        val done = setup.row(id)
        assertEquals(OutboxStatus.Done, done.status)
        assertEquals(3, done.attempts)
        assertNull(done.lastError)
    }

    @Test
    fun `A message that keeps failing is given up on and kept to see what failed`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        val dispatcher = setup.dispatcher()
        setup.handler.action = { throw IllegalStateException("Still down") }

        repeat(3) {
            setup.makeDue(id)
            dispatcher.processDue()
        }

        setup.makeDue(id)
        assertEquals(0, dispatcher.processDue())
        val row = setup.row(id)
        assertEquals(OutboxStatus.Dead, row.status)
        assertEquals(3, row.attempts)
        assertTrue(row.lastError!!.contains("Still down"))
        assertEquals(3, setup.handler.handled.size)
    }

    @Test
    fun `A permanent failure is given up on at once`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        val dispatcher = setup.dispatcher()
        setup.handler.action = { throw OutboxPermanentFailureException("Makes no sense") }

        dispatcher.processDue()

        val row = setup.row(id)
        assertEquals(OutboxStatus.Dead, row.status)
        assertEquals(1, row.attempts)
        assertTrue(row.lastError!!.contains("Makes no sense"))
    }

    @Test
    fun `A message of a type nothing handles is given up on`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue(type = "test.other")
        val dispatcher = setup.dispatcher()

        dispatcher.processDue()

        val row = setup.row(id)
        assertEquals(OutboxStatus.Dead, row.status)
        assertTrue(row.lastError!!.contains("test.other"))
        assertTrue(setup.handler.handled.isEmpty())
    }

    @Test
    fun `Dispatchers at the same moment handle each message once`() = runBlocking {
        val setup = setUp()
        val ids = mutableListOf<UUID>()
        repeat(60) { ids += setup.enqueue() }

        val handlers = List(4) { Handler() }
        val dispatchers = handlers.map { setup.dispatcher(it) }

        val handled = withTimeout(60_000) { coroutineScope { dispatchers.map { d -> async(Dispatchers.Default) { d.processDue() } }.awaitAll() } }

        val all = handlers.flatMap { it.handled }
        assertEquals(60, handled.sum())
        assertEquals(60, all.size)
        assertEquals(60, all.distinct().size)
        assertEquals(ids.toSet(), all.toSet())
        assertEquals(setOf(OutboxStatus.Done), ids.map { setup.row(it).status }.toSet())
        // Each of them did some, rather than one doing the lot
        assertTrue(handlers.count { it.handled.isNotEmpty() } > 1)
    }

    @Test
    fun `Messages are handled in the order they were written even within a second`() = runBlocking {
        val setup = setUp()
        val ids = mutableListOf<UUID>()
        repeat(30) { ids += setup.enqueue() }

        val dispatcher = setup.dispatcher()
        dispatcher.processDue()

        assertEquals(ids, setup.handler.handled.toList())
    }

    @Test
    fun `A message whose lease ran out is taken over`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        // As if another dispatcher took it and died
        setup.db.execute(
            "UPDATE OutboxMessage SET LockedBy = ?, LockedUntil = ?, Attempts = 1 WHERE Id = ?",
            UUID.randomUUID(),
            Instant.now().minus(Duration.ofMinutes(1)),
            id,
        )
        val dispatcher = setup.dispatcher()

        dispatcher.processDue()

        val row = setup.row(id)
        assertEquals(OutboxStatus.Done, row.status)
        assertEquals(2, row.attempts)
    }

    @Test
    fun `A message someone is still handling is left alone`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        setup.db.execute(
            "UPDATE OutboxMessage SET LockedBy = ?, LockedUntil = ?, Attempts = 1 WHERE Id = ?",
            UUID.randomUUID(),
            Instant.now().plus(Duration.ofMinutes(1)),
            id,
        )
        val dispatcher = setup.dispatcher()

        assertEquals(0, dispatcher.processDue())

        assertEquals(OutboxStatus.Pending, setup.row(id).status)
        assertTrue(setup.handler.handled.isEmpty())
    }

    @Test
    fun `A message that used up its attempts by its dispatcher dying is given up on`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        setup.db.execute(
            "UPDATE OutboxMessage SET LockedBy = ?, LockedUntil = ?, Attempts = 3 WHERE Id = ?",
            UUID.randomUUID(),
            Instant.now().minus(Duration.ofMinutes(1)),
            id,
        )
        val dispatcher = setup.dispatcher()

        assertEquals(0, dispatcher.processDue())

        val row = setup.row(id)
        assertEquals(OutboxStatus.Dead, row.status)
        assertTrue(row.lastError!!.contains("kept stopping"))
        assertTrue(setup.handler.handled.isEmpty())
    }

    @Test
    fun `A dispatcher that is too slow cannot undo the one that took over`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        val slow = Handler()
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        slow.action = {
            started.complete(Unit)
            release.await()
            throw IllegalStateException("Too late to matter")
        }
        val slowDispatcher = setup.dispatcher(slow)
        val fastDispatcher = setup.dispatcher(Handler())

        val slowRun = async(Dispatchers.Default) { slowDispatcher.processDue() }

        withTimeout(10_000) { started.await() }
        // Its lease runs out, and the other one takes it and finishes
        setup.db.execute("UPDATE OutboxMessage SET LockedUntil = ? WHERE Id = ?", Instant.now().minus(Duration.ofMinutes(1)), id)
        fastDispatcher.processDue()
        val done = setup.row(id)

        release.complete(Unit)
        withTimeout(10_000) { slowRun.await() }

        val row = setup.row(id)
        assertEquals(OutboxStatus.Done, done.status)
        assertEquals(OutboxStatus.Done, row.status)
        assertEquals(done.completedAt, row.completedAt)
        assertNull(row.lastError)
        assertEquals(done.nextAttemptAt, row.nextAttemptAt)
    }

    @Test
    fun `Messages that are done are kept for a while and then removed`() = runBlocking {
        val setup = setUp()
        val old = setup.enqueue()
        val recent = setup.enqueue()
        val dispatcher = setup.dispatcher()
        dispatcher.processDue()
        setup.db.execute("UPDATE OutboxMessage SET CompletedAt = ? WHERE Id = ?", Instant.now().minus(Duration.ofDays(8)), old)
        // The purge only looks now and then, so use a dispatcher that hasn't yet
        val later = setup.dispatcher()

        later.processDue()

        assertFalse(setup.db.exists("SELECT 1 FROM OutboxMessage WHERE Id = ?", old))
        assertTrue(setup.db.exists("SELECT 1 FROM OutboxMessage WHERE Id = ?", recent))
    }

    @Test
    fun `A dispatcher only handles the messages of the tenant it is for`() = runBlocking {
        val setup = setUp()
        val other = TestTenant.create()
        val mine = setup.enqueue()
        val theirs = setup.enqueue(tenantId = other.tenantId)
        val dispatcher = setup.dispatcher()

        dispatcher.processDue()

        assertEquals(OutboxStatus.Done, setup.row(mine).status)
        assertEquals(OutboxStatus.Pending, setup.row(theirs).status)
        assertEquals(listOf(mine), setup.handler.handled.toList())
    }

    @Test
    fun `A message in a transaction that does not commit is never handled`() = runBlocking {
        val setup = setUp()
        val db = setup.newClient()

        class NotCommitted : RuntimeException()
        assertThrows<NotCommitted> {
            runBlocking {
                db.legacyTransaction {
                    OutboxWriter(db).enqueue(setup.tenant.tenantId, type, Note("never"))
                    // Not committed
                    throw NotCommitted()
                }
            }
        }

        assertEquals(0, setup.db.count("SELECT COUNT(*) FROM OutboxMessage WHERE TenantId = ?", setup.tenant.tenantId))
    }

    @Test
    fun `Telling the dispatcher wakes it before it would have looked`() = runBlocking {
        val setup = setUp()
        val signal = OutboxSignal()
        val dispatcher =
            OutboxDispatcher(
                setup.newClient(),
                listOf(setup.handler),
                signal,
                OutboxOptions(tenantId = setup.tenant.tenantId, pollInterval = Duration.ofMinutes(5)),
                BookASpaceMetrics.noop(),
            )
        val running = CoroutineScope(Dispatchers.Default).launch { dispatcher.run() }
        try {
            // Let it look, find nothing, and go to sleep
            delay(500)

            setup.enqueue()
            signal.notifyNew()

            val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while (setup.handler.handled.isEmpty() && System.nanoTime() < deadline) {
                delay(50)
            }

            assertEquals(1, setup.handler.handled.size)
        } finally {
            running.cancelAndJoin()
        }
    }

    private val onlyNowType = "test.only-now"

    /** Only worth doing at the time, so it is skipped for an organisation that can't be used. */
    private inner class OnlyNowHandler : OutboxHandler {
        override val type: String get() = onlyNowType

        val handled = ConcurrentLinkedQueue<UUID>()

        override val whenTenantInactive: OutboxInactiveTenantPolicy get() = OutboxInactiveTenantPolicy.Skip

        override suspend fun handle(message: app.bookaspace.outbox.OutboxMessage) {
            handled.add(message.id)
        }
    }

    @ParameterizedTest
    @EnumSource(value = TenantStatus::class, names = ["Suspended", "PendingDeletion"])
    fun `Messages of an organisation that cannot be used wait untried and are handled when it can be`(status: TenantStatus) = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        val dispatcher = setup.dispatcher()
        setup.setStatus(status)

        val handled = dispatcher.processDue()

        assertEquals(0, handled)
        assertTrue(setup.handler.handled.isEmpty())
        assertEquals(OutboxStatus.Pending, setup.row(id).status)
        // Not tried, so waiting doesn't use up its attempts
        assertEquals(0, setup.row(id).attempts)

        setup.setStatus(TenantStatus.Active)
        assertEquals(1, dispatcher.processDue())
        assertEquals(listOf(id), setup.handler.handled.toList())
        assertEquals(OutboxStatus.Done, setup.row(id).status)
    }

    @Test
    fun `Messages only worth handling at the time are skipped for an organisation that cannot be used and stay skipped`() = runBlocking {
        val setup = setUp()
        val onlyNow = OnlyNowHandler()
        val dispatcher =
            OutboxDispatcher(setup.newClient(), listOf(setup.handler, onlyNow), OutboxSignal(), OutboxOptions(tenantId = setup.tenant.tenantId), BookASpaceMetrics.noop())
        val told = setup.enqueue(onlyNowType)
        val kept = setup.enqueue()
        setup.setStatus(TenantStatus.Suspended)

        dispatcher.processDue()

        val row = setup.row(told)
        assertEquals(OutboxStatus.Skipped, row.status)
        assertNotNull(row.completedAt)
        assertTrue(row.lastError!!.contains("Skipped"))
        assertEquals(0, row.attempts)
        assertTrue(onlyNow.handled.isEmpty())
        // What can wait, waits
        assertEquals(OutboxStatus.Pending, setup.row(kept).status)

        // Made active again, it is not done after all, and what waited is
        setup.setStatus(TenantStatus.Active)
        dispatcher.processDue()
        assertTrue(onlyNow.handled.isEmpty())
        assertEquals(OutboxStatus.Skipped, setup.row(told).status)
        assertEquals(listOf(kept), setup.handler.handled.toList())

        // And what is only worth doing at the time is done at the time, for an organisation that can be used
        val next = setup.enqueue(onlyNowType)
        dispatcher.processDue()
        assertEquals(listOf(next), onlyNow.handled.toList())
    }

    @Test
    fun `Another organisations messages are not held because this one is suspended`() = runBlocking {
        val suspended = setUp()
        val busy = setUp()
        val held = suspended.enqueue()
        val sent = busy.enqueue()
        suspended.setStatus(TenantStatus.Suspended)

        suspended.dispatcher().processDue()
        busy.dispatcher().processDue()

        assertEquals(OutboxStatus.Pending, suspended.row(held).status)
        assertEquals(OutboxStatus.Done, busy.row(sent).status)
        assertEquals(listOf(sent), busy.handler.handled.toList())
    }

    @Test
    fun `Skipped messages are kept for as long as done ones and then deleted`() = runBlocking {
        val setup = setUp()
        val onlyNow = OnlyNowHandler()
        fun dispatcher(db: Database) =
            OutboxDispatcher(db, listOf(onlyNow), OutboxSignal(), OutboxOptions(tenantId = setup.tenant.tenantId, retention = Duration.ofDays(7)), BookASpaceMetrics.noop())
        val dispatcher = dispatcher(setup.newClient())
        val recent = setup.enqueue(onlyNowType)
        val old = setup.enqueue(onlyNowType)
        setup.setStatus(TenantStatus.Suspended)
        dispatcher.processDue()
        setup.db.execute("UPDATE OutboxMessage SET CompletedAt = ? WHERE Id = ?", Instant.now().minus(Duration.ofDays(8)), old)

        // A dispatcher looks to purge only once an hour, so this is a fresh one
        val fresh = dispatcher(setup.newClient())
        fresh.processDue()

        assertTrue(setup.db.exists("SELECT 1 FROM OutboxMessage WHERE Id = ?", recent))
        assertFalse(setup.db.exists("SELECT 1 FROM OutboxMessage WHERE Id = ?", old))
    }

    @Test
    fun `What came of each message is counted by its type and how long it took is timed`() = runBlocking {
        val setup = setUp()
        MetricsRecorder().use { metrics ->
            val dispatcher = setup.dispatcher(metrics = metrics.metrics)
            var slow = 0
            setup.handler.action = { message ->
                delay(30)
                if (setup.row(message.id).payload.contains("fail")) {
                    slow++
                    throw IllegalStateException("Telegram is down")
                }
            }

            setup.enqueue()
            dispatcher.processDue()
            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "type" to type, "outcome" to "done"))

            // Fails, and is tried again, and is given up on after the third
            val failing = OutboxWriter(setup.db).enqueue(setup.tenant.tenantId, type, Note("fail"))
            repeat(3) {
                setup.makeDue(failing)
                dispatcher.processDue()
            }

            assertEquals(3, slow)
            assertEquals(2.0, metrics.sum("bookaspace.outbox.messages", "type" to type, "outcome" to "retry"))
            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "type" to type, "outcome" to "dead"))
            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "type" to type, "outcome" to "done"))

            // Every go is timed, whether or not it worked, and by type
            assertEquals(4L, metrics.recorded("bookaspace.outbox.handle.duration", "type" to type))
            val range = metrics.range("bookaspace.outbox.handle.duration", "type" to type)!!
            assertTrue(range.start >= 0.03 && range.endInclusive < 30)
        }
    }

    @Test
    fun `Messages given up on at once are counted and so are those nothing handles`() = runBlocking {
        val setup = setUp()
        MetricsRecorder().use { metrics ->
            val dispatcher = setup.dispatcher(metrics = metrics.metrics)
            setup.handler.action = { throw OutboxPermanentFailureException("Makes no sense") }

            setup.enqueue()
            setup.enqueue(type = "test.other")
            dispatcher.processDue()

            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "type" to type, "outcome" to "dead"))
            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "type" to "test.other", "outcome" to "dead"))
            assertEquals(0.0, metrics.sum("bookaspace.outbox.messages", "outcome" to "retry"))
        }
    }

    @Test
    fun `A message given up on because its dispatcher kept dying is counted without a type`() = runBlocking {
        val setup = setUp()
        val id = setup.enqueue()
        setup.db.execute(
            "UPDATE OutboxMessage SET LockedBy = ?, LockedUntil = ?, Attempts = 3 WHERE Id = ?",
            UUID.randomUUID(),
            Instant.now().minus(Duration.ofMinutes(1)),
            id,
        )
        MetricsRecorder().use { metrics ->
            val dispatcher = setup.dispatcher(metrics = metrics.metrics)

            dispatcher.processDue()

            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "outcome" to "dead"))
            assertEquals(0L, metrics.recorded("bookaspace.outbox.handle.duration"))
        }
    }

    @Test
    fun `Messages skipped for an organisation that cannot be used are counted by type and a dispatcher that has nothing to skip counts nothing`() = runBlocking {
        val setup = setUp()
        val onlyNow = OnlyNowHandler()
        MetricsRecorder().use { metrics ->
            val dispatcher =
                OutboxDispatcher(
                    setup.newClient(),
                    listOf(setup.handler, onlyNow),
                    OutboxSignal(),
                    OutboxOptions(tenantId = setup.tenant.tenantId),
                    metrics.metrics,
                )

            dispatcher.processDue()
            assertEquals(0.0, metrics.sum("bookaspace.outbox.messages"))

            setup.enqueue(onlyNowType)
            setup.enqueue(onlyNowType)
            val waiting = setup.enqueue()
            setup.setStatus(TenantStatus.Suspended)
            dispatcher.processDue()
            dispatcher.processDue()

            assertEquals(2.0, metrics.sum("bookaspace.outbox.messages", "type" to onlyNowType, "outcome" to "skipped"))
            // What waits is not counted until it is handled, and is not timed
            assertEquals(0.0, metrics.sum("bookaspace.outbox.messages", "type" to type))
            assertEquals(0L, metrics.recorded("bookaspace.outbox.handle.duration"))

            setup.setStatus(TenantStatus.Active)
            dispatcher.processDue()
            assertEquals(OutboxStatus.Done, setup.row(waiting).status)
            assertEquals(1.0, metrics.sum("bookaspace.outbox.messages", "type" to type, "outcome" to "done"))
        }
    }

    private fun assertBetween(low: Duration, actual: Duration, high: Duration) {
        assertTrue(actual in low..high, "Expected $actual to be between $low and $high")
    }
}
