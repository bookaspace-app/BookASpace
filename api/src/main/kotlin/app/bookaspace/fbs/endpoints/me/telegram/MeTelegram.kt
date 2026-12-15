@file:UseSerializers(UuidSerializer::class, InstantSerializer::class)

package app.bookaspace.fbs.endpoints.me.telegram

import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.json.InstantSerializer
import app.bookaspace.fbs.json.UuidSerializer
import app.bookaspace.fbs.telegramlinks.TelegramLinker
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
fun registerMeTelegram(r: Routes, linker: TelegramLinker) {
    r.clerk {
        get("/Me/Telegram") { getStatus(linker) }
        post("/Me/Telegram/Link", policy = RateLimitPolicies.LINK_TELEGRAM) { startLink(linker) }
        delete("/Me/Telegram") { unlink(linker) }
    }
}

private suspend fun EndpointContext<NoRequest>.getStatus(linker: TelegramLinker) {
    val account = currentAccount() ?: return sendUnauthorized()

    val status = linker.get(account.id)
    sendOk(GetResponse(status.linked, status.linkedAt))
}

private suspend fun EndpointContext<NoRequest>.startLink(linker: TelegramLinker) {
    val account = currentAccount() ?: return sendUnauthorized()

    val started = linker.start(account.id)
    sendOk(LinkResponse(started.url, started.expiresAt))
}

private suspend fun EndpointContext<NoRequest>.unlink(linker: TelegramLinker) {
    val account = currentAccount() ?: return sendUnauthorized()

    linker.unlink(account.id)
    sendNoContent()
}
