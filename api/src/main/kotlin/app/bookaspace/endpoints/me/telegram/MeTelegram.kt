@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.endpoints.me.telegram

import app.bookaspace.app.CoreServices
import app.bookaspace.json.InstantSerializer
import app.bookaspace.ratelimiting.limited
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.tenancy.account
import app.bookaspace.tenancy.clerkRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** `GET /Me/Telegram`'s response. */
@Serializable
class GetResponse(val linked: Boolean, val linkedAt: Instant? = null)

/** `POST /Me/Telegram/Link`'s response. */
@Serializable
class LinkResponse(
    /** A link to open in Telegram, which starts the bot and tells it whose account to link the chat to. */
    val url: String,
    val expiresAt: Instant,
)

/**
 * `GET /Me/Telegram`, `POST /Me/Telegram/Link` and `DELETE /Me/Telegram`: connecting Telegram to the signed in account.
 *
 * The link works once, for ten minutes, and a new one replaces it. The chat that is connected already stays until the new one is opened.
 * Disconnecting stops notifications going to Telegram, and a link that was made and not used from working.
 */
fun Route.meTelegramRoutes(core: CoreServices) {
    val linker = core.slices.outbox.linker

    clerkRoutes(core) {
        get("/Me/Telegram") {
            val status = linker.get(call.account(core).id)
            call.respond(GetResponse(status.linked, status.linkedAt))
        }

        limited(RateLimitPolicies.LINK_TELEGRAM) {
            post("/Me/Telegram/Link") {
                val started = linker.start(call.account(core).id)
                call.respond(LinkResponse(started.url, started.expiresAt))
            }
        }

        delete("/Me/Telegram") {
            linker.unlink(call.account(core).id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
