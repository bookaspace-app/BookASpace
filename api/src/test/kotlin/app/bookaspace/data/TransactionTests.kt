package app.bookaspace.data

import app.bookaspace.accounts.Account
import app.bookaspace.accounts.AccountRepository
import app.bookaspace.accounts.Accounts
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.testing.MetricsRecorder
import app.bookaspace.testing.TestDatabase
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
import org.jetbrains.exposed.v1.jdbc.selectAll

/** What `transaction { }` does with its connection, from inside it and from other coroutines. */
class TransactionTests {
    private fun account(name: String? = null) = Account(UUID.randomUUID(), clerkUserId = UUID.randomUUID().toString(), name = name)

    private suspend fun Database.addAccount(account: Account = account()) = AccountRepository(this).insert(account)

    private suspend fun Database.accountCount(): Long = transaction { Accounts.selectAll().count() }

    private suspend fun withDatabase(maxPool: Int? = null, block: suspend (Database, TestDatabase) -> Unit) {
        TestDatabase.create(withSchema = true).use { database ->
            val db = Database(database.connectionString.copy(maxPoolSize = maxPool, connectionTimeoutSeconds = 5), BookASpaceMetrics.noop())
            db.use { block(it, database) }
        }
    }

    /** Looks at the database from a coroutine that is not in the transaction, as another request would. */
    private suspend fun Database.countElsewhere(): Long = CoroutineScope(Dispatchers.IO).async { accountCount() }.await()

    @Test
    fun `What a transaction writes is seen by its own statements and by nobody else until it commits`() = runBlocking {
        withDatabase { db, _ ->
            db.transaction {
                db.addAccount()

                assertEquals(1, db.accountCount())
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
            assertEquals(42, db.transaction { 42 })

            val failure = assertFailsWith<NoSuchElementException> { db.transaction { db.addAccount(); throw NoSuchElementException("not found") } }

            assertEquals("not found", failure.message)
            assertEquals(0, db.accountCount())
        }
    }

    @Test
    fun `A transaction inside another is part of it, so the outer one decides`() = runBlocking {
        withDatabase { db, _ ->
            assertFailsWith<IllegalStateException> {
                db.transaction {
                    db.transaction { db.addAccount() }
                    assertEquals(1, db.accountCount())
                    error("The outer one fails")
                }
            }
            assertEquals(0, db.accountCount())

            db.transaction {
                db.transaction { db.addAccount() }
                db.addAccount()
            }
            assertEquals(2, db.accountCount())
        }
    }

    @Test
    fun `Coroutines of a transaction that run at once take turns on its connection`() = runBlocking {
        withDatabase { db, _ ->
            db.transaction {
                coroutineScope { (1..20).map { async { db.addAccount() } }.awaitAll() }
                assertEquals(20, db.accountCount())
            }

            assertEquals(20, db.countElsewhere())
        }
    }

    @Test
    fun `A transaction of one database is not the transaction of another`() = runBlocking {
        withDatabase { a, test ->
            test.connect().use { b ->
                assertFailsWith<IllegalStateException> {
                    a.transaction {
                        assertFalse(b.inTransaction())
                        b.addAccount()
                        error("Rolls back a, and not b")
                    }
                }

                assertEquals(1, b.accountCount())
            }
        }
    }

    @Test
    fun `What outlives the transaction with its context cannot use the connection that has gone back to the pool`() = runBlocking {
        withDatabase { db, _ ->
            var kept: kotlin.coroutines.CoroutineContext? = null
            // Without its job, which has finished and would cancel what runs under it before the check that is being tested
            db.transaction { kept = currentCoroutineContext().minusKey(Job) }

            val failure = assertFailsWith<IllegalStateException> { withContext(kept!!) { db.accountCount() } }
            assertTrue(failure.message!!.contains("ended"))
            assertFailsWith<IllegalStateException> { withContext(kept!!) { db.transaction { 1 } } }
        }
    }

    @Test
    fun `Cancelling rolls the transaction back and gives the connection back`() = runBlocking {
        withDatabase(maxPool = 1) { db, _ ->
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.IO) {
                    db.transaction {
                        db.addAccount()
                        started.complete(Unit)
                        delay(60_000)
                    }
                }
            started.await()
            job.cancelAndJoin()

            // With one connection in the pool, this could not run if it was still held
            assertEquals(0, db.accountCount())
        }
    }

    @Test
    fun `No connection is lost to transactions that succeed, fail or are asked for twice`() = runBlocking {
        withDatabase(maxPool = 2) { db, _ ->
            repeat(15) { i ->
                if (i % 3 == 0) {
                    assertFailsWith<IllegalStateException> { db.transaction { db.addAccount(); error("fails") } }
                } else {
                    db.transaction { db.addAccount() }
                }
                // A statement that fails, in a transaction and outside
                assertFailsWith<java.sql.SQLException> { db.transaction { exec("SELECT * FROM NoSuchTable") } }
            }

            assertEquals(10, db.accountCount())
        }
    }

    @Test
    fun `A transaction that is asked to retry runs again for what the database turns away, and not for the rest`() = runBlocking {
        withDatabase { db, _ ->
            var calls = 0
            val result =
                db.transaction(retry = true) {
                    db.addAccount()
                    if (++calls < 3) throw java.sql.SQLException("Deadlock found when trying to get lock; try restarting transaction")
                    "done"
                }

            assertEquals("done", result)
            assertEquals(3, calls)
            // The tries that failed were rolled back
            assertEquals(1, db.accountCount())

            calls = 0
            assertFailsWith<NoSuchElementException> { db.transaction(retry = true) { calls++; throw NoSuchElementException() } }
            assertEquals(1, calls)

            assertFailsWith<IllegalArgumentException> { db.transaction { db.transaction(retry = true) { 1 } } }
        }
    }

    @Test
    fun `Two transactions that want the same row take turns, and one that is turned away is run again`() = runBlocking {
        withDatabase { db, _ ->
            val shared = account("shared")
            db.addAccount(shared)
            val accounts = AccountRepository(db)

            coroutineScope {
                (1..8).map {
                    async(Dispatchers.IO) {
                        db.transaction(retry = true) {
                            // Read with a lock: a plain select in a TiDB transaction reads as of the start of it, and would see what was there before the one that had the lock
                            val current = accounts.lock(shared.id)!!
                            accounts.save(current.copy(name = (current.name ?: "") + "x"))
                        }
                    }
                }.awaitAll()
            }

            assertEquals("sharedxxxxxxxx", accounts.find(shared.id)!!.name)
        }
    }

    @Test
    fun `Statements are timed by what kind they are and the ones that fail are counted, without what they say`() = runBlocking {
        val recorder = MetricsRecorder()
        TestDatabase.create(withSchema = true).use { database ->
            database.connect(recorder.metrics).use { db ->
                db.addAccount()
                db.accountCount()
                db.transaction { exec("UPDATE accounts SET created_at = created_at") }

                assertTrue(recorder.recorded("bookaspace.db.query.duration", "operation" to "select") > 0)
                assertTrue(recorder.recorded("bookaspace.db.query.duration", "operation" to "insert") > 0)
                assertTrue(recorder.recorded("bookaspace.db.query.duration", "operation" to "update") > 0)
                assertTrue(recorder.recorded("bookaspace.db.query.duration", "operation" to "commit") > 0)
                val range = recorder.range("bookaspace.db.query.duration")!!
                assertTrue(range.start >= 0 && range.endInclusive < 60, "$range")
                assertEquals(0.0, recorder.sum("bookaspace.db.query.errors"))

                // What the table is called is not in what is counted
                assertFailsWith<java.sql.SQLException> { db.transaction { exec("SELECT * FROM ThereIsNoSuchTable") } }
                assertEquals(1.0, recorder.sum("bookaspace.db.query.errors", "operation" to "select"))
                assertFailsWith<java.sql.SQLException> { db.transaction { exec("DROP TABLE ThereIsNoSuchTable") } }
                assertEquals(1.0, recorder.sum("bookaspace.db.query.errors", "operation" to "other"))
                assertFalse(recorder.tagValues("bookaspace.db.query.errors").any { it.contains("ThereIsNoSuchTable") })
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
