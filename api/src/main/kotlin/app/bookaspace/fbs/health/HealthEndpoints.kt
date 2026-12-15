package app.bookaspace.fbs.health

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.Routes
import io.ktor.http.ContentType

/**
 * The health endpoints (`MapDefaultEndpoints` of `Fbs.ServiceDefaults`).
 *
 * `/health` is for hosts such as Coolify, which call it from inside the container to decide when a new version can replace the old one. All health
 * checks must pass (the API is responsive, and [DatabaseHealthCheck]: the database answers), and it only answers `Healthy` or `Unhealthy` (a 503), with no
 * details, so it is safe to expose, and it is there in production, without signing in. Adding more health checks endpoints to applications in
 * non-development environments has security implications, so `/alive`, for which only the liveness check (the API is responsive) has to pass, is only there in development.
 *
 * As `MapHealthChecks` did, they answer for any method (GET, POST, PUT and DELETE here, and any case of the path), and say not to keep the answer.
 */
class HealthEndpoints(private val database: DatabaseHealthCheck, private val development: Boolean) {
    fun register(r: Routes) {
        r.anonymous {
            for (path in listOf("/health") + if (development) listOf("/alive") else emptyList()) {
                val ready = path == "/health"
                get(path) { answer(ready) }
                post(path) { answer(ready) }
                put(path) { answer(ready) }
                delete(path) { answer(ready) }
            }
        }
    }

    private suspend fun EndpointContext<NoRequest>.answer(checkDatabase: Boolean) {
        val healthy = !checkDatabase || database.isHealthy()
        setHeader("Cache-Control", "no-store, no-cache")
        setHeader("Expires", "Thu, 01 Jan 1970 00:00:00 GMT")
        setHeader("Pragma", "no-cache")
        sendBytes((if (healthy) "Healthy" else "Unhealthy").toByteArray(Charsets.UTF_8), ContentType.Text.Plain, if (healthy) 200 else 503)
    }

    companion object {
        /** The paths that are health checks, which are not part of the API that the OpenAPI document describes. */
        val PATHS = setOf("/health", "/alive")
    }
}
