package app.bookaspace.fbs.health

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.route

/**
 * The health endpoints.
 *
 * `/health` is for hosts such as Coolify, which call it from inside the container to decide when a new version can replace the old one. All health
 * checks must pass (the API is responsive, and [DatabaseHealthCheck]: the database answers), and it only answers `Healthy` or `Unhealthy` (a 503), with no
 * details, so it is safe to expose, and it is there in production, without signing in. Adding more health checks endpoints to applications in
 * non-development environments has security implications, so `/alive`, for which only the liveness check (the API is responsive) has to pass, is only there in development.
 *
 * They answer for GET, POST, PUT and DELETE, and say not to keep the answer. Any other method is a 405: the .NET version's `MapHealthChecks` answered those too.
 */
fun Route.healthRoutes(database: DatabaseHealthCheck, development: Boolean) {
    val methods = setOf(HttpMethod.Get, HttpMethod.Post, HttpMethod.Put, HttpMethod.Delete)
    for (path in listOf("/health") + if (development) listOf("/alive") else emptyList()) {
        val ready = path == "/health"
        route(path) {
            handle {
                if (call.request.local.method !in methods) return@handle call.respond(HttpStatusCode.MethodNotAllowed)
                val healthy = !ready || database.isHealthy()
                call.response.header(HttpHeaders.CacheControl, "no-store, no-cache")
                call.response.header(HttpHeaders.Expires, "Thu, 01 Jan 1970 00:00:00 GMT")
                call.response.header(HttpHeaders.Pragma, "no-cache")
                call.respondBytes((if (healthy) "Healthy" else "Unhealthy").toByteArray(), ContentType.Text.Plain, if (healthy) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable)
            }
        }
    }
}

/** The paths that are health checks, which are not part of the API that the OpenAPI document describes. */
val HEALTH_PATHS = setOf("/health", "/alive")
