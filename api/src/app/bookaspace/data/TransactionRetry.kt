package app.bookaspace.data

import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.telemetry.measure
import app.bookaspace.telemetry.tags
import io.opentelemetry.api.trace.Tracer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * Runs a transaction again when the database gave up on it for a reason that another go will get past: a deadlock, a lock wait that ran out, TiDB giving up
 * on a pessimistic lock ("pessimistic lock retry limit reached") or a write conflict. The transaction was rolled back, so none of these has changed anything. The
 * work has to be the whole transaction, from taking the locks, and must not do anything outside the database until it has committed. Anything else is not retried.
 *
 * Usually used as `db.transaction(retry = true) { ... }`.
 */
class TransactionRetry(private val metrics: BookASpaceMetrics, private val tracer: Tracer = metrics.tracer) {
    /** Runs [attempt], and again after a short random wait if it fails for one of those reasons, up to [ATTEMPTS] times. Cancelling stops it. */
    suspend fun <T> run(attempt: suspend () -> T): T {
        var n = 1
        while (true) {
            try {
                return attempt()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = reasonOf(e) ?: throw e
                if (n >= ATTEMPTS) {
                    metrics.transactionsGivenUp.add(1, tags("reason" to reason))
                    throw e
                }
                metrics.transactionRetries.add(1, tags("reason" to reason))
                // Longer each time, and different for each caller, so those that collided don't do so again together
                tracer.spanBuilder("db.retry.backoff").setAttribute("bookaspace.db.retry.reason", reason).startSpan().measure {
                    delay(Random.nextLong(5, 25L * n))
                }
                n++
            }
        }
    }

    companion object {
        const val ATTEMPTS = 5

        private val transient =
            mapOf(
                "pessimistic lock retry limit reached" to "lock_retry_limit",
                "Deadlock found" to "deadlock",
                "Lock wait timeout exceeded" to "lock_wait_timeout",
                "Write conflict" to "write_conflict",
            )

        /** Why the database turned it away, as something to tag by, or null if it isn't one of those. */
        private fun reasonOf(e: Throwable): String? =
            generateSequence(e) { it.cause }.take(10).firstNotNullOfOrNull { cause ->
                transient.entries.firstOrNull { cause.message?.contains(it.key, ignoreCase = true) == true }?.value
            }
    }
}
