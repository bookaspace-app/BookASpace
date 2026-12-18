package app.bookaspace.endpoints.bot

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.me.telegram.meTelegramRoutes
import io.ktor.server.routing.Route

/** The routes of the bot and of linking Telegram: `POST /bot` (Telegram's webhook) and `/me/telegram`. */
fun Route.outboxRoutes(core: CoreServices) {
    botRoutes(core)
    meTelegramRoutes(core)
}
