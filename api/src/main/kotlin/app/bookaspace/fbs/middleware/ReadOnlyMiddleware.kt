package app.bookaspace.fbs.middleware

import app.bookaspace.fbs.config.Configuration
import app.bookaspace.fbs.http.Middleware
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes

/**
 * With `Maintenance:ReadOnly=true`, everything can be read and nothing can be changed, so the data can
 * be moved without anything being made in the old place after it was copied. Changes are refused with a 503
 * that says to try again. Telegram keeps the updates it sent to the bot and delivers them later. A response
 * Telegram treats as final would drop them.
 */
class ReadOnlyMiddleware(private val config: Configuration) : Middleware {
    override suspend fun handle(call: ApplicationCall, next: suspend () -> Unit) {
        val method = call.request.local.method.value
        if (config.getBoolean("Maintenance:ReadOnly", false) &&
            !method.equals("GET", ignoreCase = true) &&
            !method.equals("HEAD", ignoreCase = true) &&
            // The browser's check before a change, which changes nothing
            !method.equals("OPTIONS", ignoreCase = true)
        ) {
            call.response.header("Retry-After", "60")
            call.respondBytes(BODY.toByteArray(Charsets.UTF_8), ContentType.parse("application/problem+json"), HttpStatusCode.ServiceUnavailable)
            return
        }

        next()
    }

    private companion object {
        const val BODY =
            """{"type":"https://tools.ietf.org/html/rfc9110#section-15.6.4","title":"The service is being moved","status":503,"detail":"Nothing can be changed for a few minutes. Please try again shortly."}"""
    }
}
