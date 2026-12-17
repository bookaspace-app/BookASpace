package app.bookaspace.endpoints.bot

import app.bookaspace.app.CoreServices
import app.bookaspace.endpoints.me.telegram.meTelegramRoutes
import io.ktor.server.routing.Route

/** The Outbox slice's routes: `POST /Bot` (Telegram's webhook) and `/Me/Telegram`. */
fun Route.outboxRoutes(core: CoreServices) {
    botRoutes(core)
    meTelegramRoutes(core)
}
