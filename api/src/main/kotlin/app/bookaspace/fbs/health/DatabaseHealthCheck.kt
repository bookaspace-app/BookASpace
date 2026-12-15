package app.bookaspace.fbs.health

import app.bookaspace.fbs.data.Database
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/**
 * Whether the database answers. A new version that can't reach it isn't ready to take over from the old one,
 * which is what the hosting platform's check on `/health` is for. It says nothing about why, as that
 * endpoint is open.
 */
class DatabaseHealthCheck(private val db: Database) {
    // Not the request's: it is not waited for when the time is up
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val log = LoggerFactory.getLogger(DatabaseHealthCheck::class.java)

    /** True if the database answered `SELECT 1` within five seconds. */
    suspend fun isHealthy(): Boolean {
        try {
            // Its own coroutine, so that the wait ends when the time is up even if the statement is still blocked in the driver
            val ping = scope.async { db.ping() }
            val answered = withTimeoutOrNull(TIMEOUT_MILLIS) { ping.await() } != null
            if (!answered) ping.cancel()
            if (!answered) log.error("The database did not answer")
            return answered
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("The database did not answer", e)
            return false
        }
    }

    fun close() {
        scope.cancel()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 5_000L
    }
}
