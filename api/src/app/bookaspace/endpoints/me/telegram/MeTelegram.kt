@file:UseSerializers(InstantSerializer::class)

package app.bookaspace.endpoints.me.telegram

import app.bookaspace.app.CoreServices
import app.bookaspace.json.InstantSerializer
import app.bookaspace.ratelimiting.limited
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.tenancy.account
import app.bookaspace.tenancy.clerkRoutes
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/** `GET /me/telegram`'s response. */
@Serializable
@JsonSchema.Title("MeTelegramGetResponse")
class GetResponse(val linked: Boolean, val linkedAt: Instant? = null)

/** `POST /me/telegram/link`'s response. */
@Serializable
@JsonSchema.Title("MeTelegramLinkPostResponse")
class LinkResponse(
    /** A link to open in Telegram, which starts the bot and tells it whose account to link the chat to. */
    val url: String,
    val expiresAt: Instant,
)

/**
 * `GET /me/telegram`, `POST /me/telegram/link` and `DELETE /me/telegram`: connecting Telegram to the signed in account.
 *
 * The link works once, for ten minutes, and a new one replaces it. The chat that is connected already stays until the new one is opened.
 * Disconnecting stops notifications going to Telegram, and a link that was made and not used from working.
 */
fun Route.meTelegramRoutes(core: CoreServices) {
    val linker = core.linker

    clerkRoutes(core) {
        get("/me/telegram") {
            val status = linker.get(call.account(core).id)
            call.respond(GetResponse(status.linked, status.linkedAt))
        }

        limited(RateLimitPolicies.LINK_TELEGRAM) {
            post("/me/telegram/link") {
                val started = linker.start(call.account(core).id)
                call.respond(LinkResponse(started.url, started.expiresAt))
            }
        }

        delete("/me/telegram") {
            linker.unlink(call.account(core).id)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
