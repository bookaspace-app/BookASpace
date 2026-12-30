@file:OptIn(ExperimentalKtorApi::class)

package app.bookaspace.endpoints.webhooks

import app.bookaspace.app.CoreServices
import app.bookaspace.auth.clerk.AccountErasure
import app.bookaspace.auth.clerk.SvixSignature
import app.bookaspace.endpoints.me.export.get.exportOf
import app.bookaspace.http.RateLimitPolicies
import app.bookaspace.ratelimiting.limited
import app.bookaspace.telemetry.tags
import app.bookaspace.tenancy.account
import app.bookaspace.tenancy.clerkRoutes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.hide
import io.ktor.server.routing.post
import io.ktor.utils.io.ExperimentalKtorApi
import io.ktor.utils.io.readRemaining
import java.time.Instant
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.slf4j.LoggerFactory

/** What Clerk sends for an account is small, so anything larger isn't from Clerk. */
private const val MAX_BODY_BYTES = 256 * 1024

private val log = LoggerFactory.getLogger("app.bookaspace.endpoints.webhooks.ClerkAccountsRoutes")

private val KNOWN_TYPES = setOf("user.created", "user.updated", "user.deleted", "session.created", "session.ended", "session.removed", "session.revoked", "unknown")

/**
 * What follows from signing in with Clerk, only there when Clerk is turned on:
 *
 * - `POST /webhooks/clerk`: Clerk telling us what happened to somebody's account. Anyone can reach it, so nothing is done unless the webhook is signed with the
 *   secret only Clerk has, and one that is old is not accepted. Webhooks can be late, twice, or out of order, so what is done for one is fine if it is done again:
 *   sessions are what say who somebody is, and this only tidies up after an account is deleted. The body is read as it was sent, as that is what is signed.
 * - `GET /me/export`: a copy of what is kept about the person signed in.
 */
fun Route.clerkAccountsRoutes(core: CoreServices) {
    if (!core.settings.clerk.enabled) return

    limited(RateLimitPolicies.WEBHOOK) {
        post("/webhooks/clerk") {
            val secret = core.settings.clerk.webhookSecret
            if (secret.isNullOrBlank()) {
                log.warn("A Clerk webhook arrived but Clerk:WebhookSecret is not set, so it was not accepted.")
                core.countWebhook("unknown", "not_configured")
                return@post call.respond(HttpStatusCode.ServiceUnavailable)
            }

            val bytes = call.receiveChannel().readRemaining(MAX_BODY_BYTES + 1L).readByteArray()
            if (bytes.size > MAX_BODY_BYTES) return@post call.respond(HttpStatusCode.PayloadTooLarge)

            val headers = call.request.headers
            val body = String(bytes, Charsets.UTF_8)
            if (!SvixSignature.isValid(secret, headers["svix-id"], headers["svix-timestamp"], headers["svix-signature"], body, Instant.now())) {
                log.warn("Rejected a Clerk webhook without a valid signature.")
                core.countWebhook("unknown", "invalid_signature")
                return@post call.respond(HttpStatusCode.Unauthorized)
            }

            // Signed, so it is from Clerk, but if it is not something to do anything about, it is not an error
            val event = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: IllegalArgumentException) { null }
            if (event == null) log.warn("A Clerk webhook could not be read.")
            val type = event?.string("type")
            if (event != null) core.countWebhook(type, "accepted")

            val clerkUserId = (event?.get("data") as? JsonObject)?.string("id")
            if (type == "user.deleted" && !clerkUserId.isNullOrEmpty()) {
                val erased = AccountErasure(core.repos, core.metrics, core.clock).erase(clerkUserId)
                log.info("Clerk user was deleted, and {}.", if (erased) "their account was erased" else "there was nothing to erase")
            }

            call.respond(HttpStatusCode.OK)
        }.hide()
    }

    clerkRoutes(core) {
        limited(RateLimitPolicies.EXPORT) {
            get("/me/export") {
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"my-data.json\"")
                call.respond(exportOf(core.repos, call.account(core), core.clock.instant()))
            }
        }
    }
}

private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

/** The type is only one of those Clerk has, and anything else is "other", so what is sent can't make up lines to count. */
private fun CoreServices.countWebhook(type: String?, result: String) {
    metrics.webhooks.add(1, tags("type" to (if (type in KNOWN_TYPES) type else "other"), "result" to result))
}
