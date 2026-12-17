package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.legacy.*
import app.bookaspace.fbs.data.legacy.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.testing.MetricsRecorder
import app.bookaspace.fbs.testing.TestDatabase
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** What `transaction { }` does with its connection, from inside it and from other coroutines. */
class TransactionTests {
    private val tenantId = UUID.randomUUID()

    private fun facility(name: String = UUID.randomUUID().toString()) = Facility(UUID.randomUUID(), tenantId, name)

    private suspend fun withDatabase(maxPool: Int? = null, block: suspend (Database, TestDatabase) -> Unit) {
        TestDatabase.create(withSchema = true).use { database ->
            val db = Database(database.connectionString.copy(maxPoolSize = maxPool, connectionTimeoutSeconds = 5), FbsMetrics.noop())
            db.use { block(it, database) }
        }
    }

    /** Looks at the database from a coroutine that is not in the transaction, as another request would. */
    private suspend fun Database.countElsewhere(): Long = CoroutineScope(Dispatchers.IO).async { count("SELECT COUNT(*) FROM Facility") }.await()

    @Test
    fun `What a transaction writes is seen by its own statements and by nobody else until it commits`() = runBlocking {
        withDatabase { db, _ ->
            db.legacyTransaction {
                db.insert(Facilities, facility())

                assertEquals(1, db.count("SELECT COUNT(*) FROM Facility"))
                assertEquals(0, db.countElsewhere())
                assertTrue(db.inTransaction())
            }

            assertEquals(1, db.countElsewhere())
            assertFalse(db.inTransaction())
        }
    }

    @Test
    fun `A transaction gives what its block gives and its exception is the one that was thrown`() = runBlocking {
        withDatabase { db, _ ->
            assertEquals(42, db.legacyTransaction { 42 })

            val failure = assertFailsWith<NoSuchElementException> { db.legacyTransaction { db.insert(Facilities, facility()); throw NoSuchElementException("not found") } }

            assertEquals("not found", failure.message)
            assertEquals(0, db.count("SELECT COUNT(*) FROM Facility"))
        }
    }

    @Test
    fun `A transaction inside another is part of it, so the outer one decides`() = runBlocking {
        withDatabase { db, _ ->
            assertFailsWith<IllegalStateException> {
                db.legacyTransaction {
                    db.legacyTransaction { db.insert(Facilities, facility()) }
                    assertEquals(1, db.count("SELECT COUNT(*) FROM Facility"))
                    error("The outer one fails")
                }
            }
            assertEquals(0, db.count("SELECT COUNT(*) FROM Facility"))

            db.legacyTransaction {
                db.legacyTransaction { db.insert(Facilities, facility()) }
                db.insert(Facilities, facility())
            }
            assertEquals(2, db.count("SELECT COUNT(*) FROM Facility"))
        }
    }

    @Test
    fun `Coroutines of a transaction that run at once take turns on its connection`() = runBlocking {
        withDatabase { db, _ ->
            db.legacyTransaction {
                coroutineScope { (1..20).map { async { db.insert(Facilities, facility()) } }.awaitAll() }
                assertEquals(20, db.count("SELECT COUNT(*) FROM Facility"))
            }

            assertEquals(20, db.countElsewhere())
        }
    }

    @Test
    fun `A transaction of one database is not the transaction of another`() = runBlocking {
        withDatabase { a, test ->
            test.connect().use { b ->
                assertFailsWith<IllegalStateException> {
                    a.legacyTransaction {
                        assertFalse(b.inTransaction())
                        b.insert(Facilities, facility())
                        error("Rolls back a, and not b")
                    }
                }

                assertEquals(1, b.count("SELECT COUNT(*) FROM Facility"))
            }
        }
    }

    @Test
    fun `What outlives the transaction with its context cannot use the connection that has gone back to the pool`() = runBlocking {
        withDatabase { db, _ ->
            var kept: kotlin.coroutines.CoroutineContext? = null
            // Without its job, which has finished and would cancel what runs under it before the check that is being tested
            db.legacyTransaction { kept = currentCoroutineContext().minusKey(Job) }

            val failure = assertFailsWith<IllegalStateException> { withContext(kept!!) { db.count("SELECT COUNT(*) FROM Facility") } }
            assertTrue(failure.message!!.contains("ended"))
            assertFailsWith<IllegalStateException> { withContext(kept!!) { db.legacyTransaction { 1 } } }
        }
    }

    @Test
    fun `Cancelling rolls the transaction back and gives the connection back`() = runBlocking {
        withDatabase(maxPool = 1) { db, _ ->
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.IO) {
                    db.legacyTransaction {
                        db.insert(Facilities, facility())
                        started.complete(Unit)
                        delay(60_000)
                    }
                }
            started.await()
            job.cancelAndJoin()

            // With one connection in the pool, this could not run if it was still held
            assertEquals(0, db.count("SELECT COUNT(*) FROM Facility"))
        }
    }

    @Test
    fun `No connection is lost to transactions that succeed, fail or are asked for twice`() = runBlocking {
        withDatabase(maxPool = 2) { db, _ ->
            repeat(15) { i ->
                if (i % 3 == 0) {
                    assertFailsWith<IllegalStateException> { db.legacyTransaction { db.insert(Facilities, facility()); error("fails") } }
                } else {
                    db.legacyTransaction { db.insert(Facilities, facility()) }
                }
                // A statement that fails, in a transaction and outside
                assertFailsWith<java.sql.SQLException> { db.query("SELECT * FROM NoSuchTable") { it.int(1) } }
                assertFailsWith<java.sql.SQLException> { db.legacyTransaction { db.query("SELECT * FROM NoSuchTable") { it.int(1) } } }
            }

            assertEquals(10, db.count("SELECT COUNT(*) FROM Facility"))
        }
    }

    @Test
    fun `A transaction that is asked to retry runs again for what the database turns away, and not for the rest`() = runBlocking {
        withDatabase { db, _ ->
            var calls = 0
            val result =
                db.legacyTransaction(retry = true) {
                    db.insert(Facilities, facility())
                    if (++calls < 3) throw java.sql.SQLException("Deadlock found when trying to get lock; try restarting transaction")
                    "done"
                }

            assertEquals("done", result)
            assertEquals(3, calls)
            // The tries that failed were rolled back
            assertEquals(1, db.count("SELECT COUNT(*) FROM Facility"))

            calls = 0
            assertFailsWith<NoSuchElementException> { db.legacyTransaction(retry = true) { calls++; throw NoSuchElementException() } }
            assertEquals(1, calls)

            assertFailsWith<IllegalArgumentException> { db.legacyTransaction { db.legacyTransaction(retry = true) { 1 } } }
        }
    }

    @Test
    fun `Two transactions that want the same row take turns, and one that is turned away is run again`() = runBlocking {
        withDatabase { db, _ ->
            val shared = facility("shared")
            db.insert(Facilities, shared)

            coroutineScope {
                (1..8).map {
                    async(Dispatchers.IO) {
                        db.legacyTransaction(retry = true) {
                            // Read with FOR UPDATE: a plain select in a TiDB transaction reads as of the start of it, and would see what was there before the one that had the lock
                            val group = db.query("SELECT `Group` FROM Facility WHERE Id = ? FOR UPDATE", shared.id) { it.stringOrNull(1) }.single()
                            db.execute("UPDATE Facility SET `Group` = ? WHERE Id = ?", (group ?: "") + "x", shared.id)
                        }
                    }
                }.awaitAll()
            }

            assertEquals("xxxxxxxx", db.find(Facilities, shared.id)!!.group)
        }
    }

    @Test
    fun `Statements are timed by what kind they are and the ones that fail are counted, without what they say`() = runBlocking {
        val recorder = MetricsRecorder()
        TestDatabase.create(withSchema = true).use { database ->
            database.connect(recorder.metrics).use { db ->
                db.insert(Facilities, facility())
                db.query("SELECT * FROM Facility") { it.string(1) }
                db.legacyTransaction { db.execute("UPDATE Facility SET Name = Name") }

                assertTrue(recorder.recorded("fbs.db.query.duration", "operation" to "select") > 0)
                assertTrue(recorder.recorded("fbs.db.query.duration", "operation" to "insert") > 0)
                assertTrue(recorder.recorded("fbs.db.query.duration", "operation" to "update") > 0)
                assertTrue(recorder.recorded("fbs.db.query.duration", "operation" to "commit") > 0)
                val range = recorder.range("fbs.db.query.duration")!!
                assertTrue(range.start >= 0 && range.endInclusive < 60, "$range")
                assertEquals(0.0, recorder.sum("fbs.db.query.errors"))

                // What the table is called is not in what is counted
                assertFailsWith<java.sql.SQLException> { db.execute("SELECT * FROM ThereIsNoSuchTable") }
                assertEquals(1.0, recorder.sum("fbs.db.query.errors", "operation" to "select"))
                assertFailsWith<java.sql.SQLException> { db.execute("DROP TABLE ThereIsNoSuchTable") }
                assertEquals(1.0, recorder.sum("fbs.db.query.errors", "operation" to "other"))
                assertFalse(recorder.tagValues("fbs.db.query.errors").any { it.contains("ThereIsNoSuchTable") })
            }
        }
    }

    @Test
    fun `The kind of a statement is its first word, and anything else is other`() {
        assertEquals("select", Database.operationOf("  \n SELECT 1"))
        assertEquals("insert", Database.operationOf("INSERT INTO x VALUES (1)"))
        assertEquals("update", Database.operationOf("update x set a = 1"))
        assertEquals("delete", Database.operationOf("DELETE\tFROM x"))
        assertEquals("other", Database.operationOf("DROP TABLE secrets"))
        assertEquals("other", Database.operationOf("WITH a AS (SELECT 1) SELECT * FROM a"))
        assertEquals("other", Database.operationOf(null))
        assertEquals("other", Database.operationOf(""))
        assertEquals("commit", Database.operationOf("COMMIT"))
    }
}
