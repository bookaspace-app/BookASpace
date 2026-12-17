package app.bookaspace.data

import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.tags
import java.util.concurrent.ThreadLocalRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Runs a transaction again when the database gave up on it for a reason that another go will get past.
 *
 * With pessimistic locking, a transaction can be rejected when many others want the same rows. TiDB
 * stops trying to lock them after a number of attempts ("pessimistic lock retry limit reached"). A deadlock or a
 * wait that runs too long is ended by the database. The transaction is rolled back, so none of these has changed
 * anything. The work has to be the whole transaction, from taking the locks, and it must not do anything outside
 * the database until the transaction has committed.
 *
 * Usually used as `db.legacyTransaction(retry = true) { ... }`.
 */
class TransactionRetry(private val metrics: BookASpaceMetrics) {
    /**
     * Runs [attempt], and again after a short random wait if it fails for one of those reasons, up to [ATTEMPTS] times.
     * Cancelling stops it trying again.
     */
    suspend fun <T> run(attempt: suspend () -> T): T {
        var n = 1
        while (true) {
            try {
                return attempt()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val reason = reasonOf(e) ?: throw e
                if (n >= ATTEMPTS) {
                    // The retries are used up, so the caller gets the error.
                    metrics.transactionsGivenUp.add(1, tags("reason" to reason))
                    throw e
                }
                // Cancelled while it was failing: the caller gets what failed, as it would have without a cancel
                if (!currentCoroutineContext().isActive) throw e
                metrics.transactionRetries.add(1, tags("reason" to reason))
                // Longer each time, and different for each caller, so those that collided don't do so again together
                delay(ThreadLocalRandom.current().nextLong(5, 25L * n))
                n++
            }
        }
    }

    companion object {
        const val ATTEMPTS = 5

        private val transient =
            listOf(
                "pessimistic lock retry limit reached" to "lock_retry_limit",
                "Deadlock found" to "deadlock",
                "Lock wait timeout exceeded" to "lock_wait_timeout",
                "Write conflict" to "write_conflict",
            )

        fun isTransient(exception: Throwable): Boolean = reasonOf(exception) != null

        /** Why the database turned it away, as something to tag by, or null if it isn't one of those. */
        private fun reasonOf(exception: Throwable): String? {
            // As .NET walks InnerException, and with a guard against a cause that leads back
            val seen = HashSet<Throwable>()
            var e: Throwable? = exception
            while (e != null && seen.add(e)) {
                val message = e.message
                if (message != null) {
                    for ((text, reason) in transient) {
                        if (message.contains(text, ignoreCase = true)) return reason
                    }
                }
                e = e.cause
            }
            return null
        }
    }
}
