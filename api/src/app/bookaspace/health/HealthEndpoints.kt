@file:OptIn(ExperimentalKtorApi::class)

package app.bookaspace.health

import app.bookaspace.data.Database
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.hide
import io.ktor.utils.io.ExperimentalKtorApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("app.bookaspace.health")

/**
 * `GET /health`, which hosts such as Coolify call from inside the container to decide when a new version can replace the old one. It is open, so it says only
 * `Healthy` (200) or `Unhealthy` (503, when the database does not answer `SELECT 1` within five seconds) and not why.
 */
fun Route.healthRoutes(db: Database) {
    get("/health") {
        val healthy = try {
            withTimeout(5.seconds) { db.ping() }
            true
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            log.error("The database did not answer")
            false
        } catch (e: Exception) {
            log.error("The database did not answer", e)
            false
        }
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(if (healthy) "Healthy" else "Unhealthy", status = if (healthy) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable)
    }.hide()
}
