package app.bookaspace.data

import app.bookaspace.testing.MetricsRecorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** Trying a transaction again when the database turned it away, and only then. */
class TransactionRetryTests {
    private fun turned(message: String = "pessimistic lock retry limit reached") = IllegalStateException("wrapper", Exception(message))

    private val recorder = MetricsRecorder()
    private val retry = TransactionRetry(recorder.metrics)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "pessimistic lock retry limit reached",
            "Deadlock found when trying to get lock; try restarting transaction",
            "Lock wait timeout exceeded; try restarting transaction",
            "Write conflict, txnStartTS=1",
        ],
    )
    fun `What the database turned away is tried again until it goes through`(reason: String) = runBlocking {
        var calls = 0

        val result = retry.run { if (++calls < 3) throw turned(reason) else "done" }

        assertEquals("done", result)
        assertEquals(3, calls)
    }

    @Test
    fun `Anything else fails at once`() = runBlocking {
        var calls = 0

        val thrown =
            assertFailsWith<NoSuchElementException> {
                retry.run<Int> {
                    calls++
                    throw NoSuchElementException("Booking does not exist.")
                }
            }

        assertEquals(1, calls)
        assertTrue(thrown.message!!.contains("does not exist"))
    }

    @Test
    fun `It gives up after a few goes with what the database said`() = runBlocking {
        var calls = 0

        val thrown =
            assertFailsWith<IllegalStateException> {
                retry.run<Int> {
                    calls++
                    throw turned()
                }
            }

        assertEquals(TransactionRetry.ATTEMPTS, calls)
        assertTrue(thrown.cause!!.message!!.contains("retry limit"))
    }

    @Test
    fun `It stops trying when cancelled`() = runBlocking {
        val scope = CoroutineScope(Job())
        var calls = 0
        var thrown: Throwable? = null

        scope
            .launch {
                try {
                    retry.run<Int> {
                        calls++
                        scope.cancel()
                        throw turned()
                    }
                } catch (e: Throwable) {
                    thrown = e
                }
            }
            .join()

        assertEquals(1, calls)
        assertTrue(thrown is IllegalStateException, "$thrown")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "pessimistic lock retry limit reached|lock_retry_limit",
            "Deadlock found when trying to get lock; try restarting transaction|deadlock",
            "Lock wait timeout exceeded; try restarting transaction|lock_wait_timeout",
            "Write conflict, txnStartTS=1|write_conflict",
        ],
    )
    fun `Each go again is counted by why the database turned it away`(reason: String, tag: String) = runBlocking {
        var calls = 0

        retry.run { if (++calls < 3) throw turned(reason) else 1 }

        assertEquals(2.0, recorder.sum("bookaspace.db.transaction.retries", "reason" to tag))
        assertEquals(2.0, recorder.sum("bookaspace.db.transaction.retries"))
        assertEquals(0.0, recorder.sum("bookaspace.db.transaction.given_up"))
    }

    @Test
    fun `One that is given up on is counted as somebody who got an error and not as one more go again`() = runBlocking {
        assertFailsWith<IllegalStateException> { retry.run<Int> { throw turned("Deadlock found") } }

        assertEquals(1.0, recorder.sum("bookaspace.db.transaction.given_up", "reason" to "deadlock"))
        assertEquals((TransactionRetry.ATTEMPTS - 1).toDouble(), recorder.sum("bookaspace.db.transaction.retries", "reason" to "deadlock"))
    }

    @Test
    fun `What fails for any other reason and what goes through first time are not counted`() = runBlocking {
        retry.run { 1 }
        assertFailsWith<NoSuchElementException> { retry.run<Int> { throw NoSuchElementException("Booking does not exist.") } }

        assertEquals(0.0, recorder.sum("bookaspace.db.transaction.retries"))
        assertEquals(0.0, recorder.sum("bookaspace.db.transaction.given_up"))
    }

    @Test
    fun `A duplicate is told by its message, whatever wraps it`() {
        assertTrue(DbErrors.isDuplicate(java.sql.SQLIntegrityConstraintViolationException("Duplicate entry 'x' for key 'UX_Y'")))
        assertTrue(turned("duplicate entry").isDuplicate())
        assertTrue(!NoSuchElementException("nothing").isDuplicate())
        assertNotNull(recorder)
    }
}
