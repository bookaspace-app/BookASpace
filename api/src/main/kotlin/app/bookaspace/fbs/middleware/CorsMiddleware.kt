package app.bookaspace.fbs.middleware

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.http.Middleware
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import java.net.URI

/**
 * The default CORS policy of the API: the web app is on another origin, and signs in with a cookie, so it needs credentials to be allowed, with any
 * header and any method, from the origins of the web app only. An origin with a wildcard in the place of the first part of its host is any subdomain of that (with the scheme and
 * port of it), as `SetIsOriginAllowedToAllowWildcardSubdomains` made it. Development allows the local dev server and the dev tunnels; everything else the
 * web app's own places.
 *
 * Done as ASP.NET's CORS middleware did it, so that what is answered is the same: a preflight (`OPTIONS` with an `Origin` and
 * `Access-Control-Request-Method`) is answered here with a 204 and, for an origin that is allowed, the headers that say so (the requested method and
 * headers are allowed as they were asked for); any other request goes on, and gets the headers if its origin is allowed. Nothing is added for an
 * origin that isn't.
 */
class CorsMiddleware(private val origins: List<String>) : Middleware {
    override suspend fun handle(call: ApplicationCall, next: suspend () -> Unit) {
        val origin = call.request.headers["Origin"]
        if (origin.isNullOrEmpty()) {
            next()
            return
        }

        val allowed = isOriginAllowed(origin)
        val requestedMethod = call.request.headers["Access-Control-Request-Method"]
        if (call.request.local.method.value.equals("OPTIONS", ignoreCase = true) && !requestedMethod.isNullOrEmpty()) {
            if (allowed) {
                call.response.header("Access-Control-Allow-Credentials", "true")
                call.request.headers["Access-Control-Request-Headers"]?.takeIf { it.isNotEmpty() }?.let { call.response.header("Access-Control-Allow-Headers", it) }
                call.response.header("Access-Control-Allow-Methods", requestedMethod)
                call.response.header("Access-Control-Allow-Origin", origin)
                call.response.header("Vary", "Origin")
            }

            call.respond(HttpStatusCode.NoContent)
            return
        }

        if (allowed) {
            call.response.header("Access-Control-Allow-Credentials", "true")
            call.response.header("Access-Control-Allow-Origin", origin)
            call.response.header("Vary", "Origin")
        }

        next()
    }

    private val exact = origins.map { it.trimEnd('/').lowercase() }.toSet()
    private val wildcardDomains = origins.map { it.trimEnd('/') }.filter { it.contains("://*.") }.mapNotNull { uriOf(it.replace("://*.", "://")) }

    internal fun isOriginAllowed(origin: String): Boolean {
        if (origin.lowercase() in exact) return true
        val uri = uriOf(origin) ?: return false
        return wildcardDomains.any { domain ->
            uri.scheme.equals(domain.scheme, ignoreCase = true) &&
                portOf(uri) == portOf(domain) &&
                uri.host.endsWith("." + domain.host, ignoreCase = true)
        }
    }

    private fun uriOf(text: String): URI? =
        try {
            URI(text).takeIf { it.isAbsolute && it.host != null }
        } catch (_: Exception) {
            null
        }

    private fun portOf(uri: URI): Int = if (uri.port != -1) uri.port else if (uri.scheme.equals("https", true)) 443 else 80

    companion object {
        /** The origins the web app can be at, in [config]'s environment. */
        fun from(config: Configuration): CorsMiddleware =
            CorsMiddleware(
                if (config.isDevelopment) {
                    listOf("http://localhost:3000", "https://*.asse.devtunnels.ms")
                } else {
                    listOf("https://*.3sib-fbs.pages.dev", "https://3sib-fbs.pages.dev", "https://bookaspace.app")
                },
            )
    }
}
