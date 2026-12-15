package app.bookaspace.fbs.endpoints.webhooks.clerk.post

import app.bookaspace.fbs.auth.clerk.AccountErasure
import app.bookaspace.fbs.auth.clerk.SvixSignature
import app.bookaspace.fbs.http.EndpointContext
import app.bookaspace.fbs.http.NoRequest
import app.bookaspace.fbs.http.RateLimitPolicies
import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.telemetry.tags
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory

/** What Clerk sends for an account is small, so anything larger isn't from Clerk. */
private const val MAX_BODY_BYTES = 256 * 1024

private val log = LoggerFactory.getLogger("app.bookaspace.fbs.endpoints.webhooks.clerk.post.Endpoint")

/**
 * `POST /webhooks/clerk`: Clerk telling us what happened to somebody's account. Anyone can reach this, so nothing is done unless the webhook is signed with
 * the secret only Clerk has, and one that is old is not accepted.
 *
 * Webhooks can be late, twice, or out of order, so what is done for one has to be fine if it is done again, and nothing depends on
 * it having arrived: sessions are what say who somebody is, and this only tidies up after an account is deleted.
 *
 * Only there when Clerk is turned on (`[RequiresClerk]`). The body is read as it was sent, as that is what is signed.
 */
fun registerWebhooksClerkPost(r: Routes) {
    if (!r.clerkEnabled) return
    r.anonymous {
        post("/webhooks/clerk", policy = RateLimitPolicies.WEBHOOK) { receiveWebhook() }
    }
}

private suspend fun EndpointContext<NoRequest>.receiveWebhook() {
    val secret = core.clerkOptions.webhookSecret
    if (secret.isNullOrBlank()) {
        log.warn("A Clerk webhook arrived but Clerk:WebhookSecret is not set, so it was not accepted.")
        countWebhook("unknown", "not_configured")
        return sendStatus(503)
    }

    val declared = call.request.contentLength()
    if (declared != null && declared > MAX_BODY_BYTES) return sendStatus(413)

    val body = readBody() ?: return sendStatus(413)

    if (!SvixSignature.isValid(secret, header("svix-id"), header("svix-timestamp"), header("svix-signature"), body, Instant.now())) {
        log.warn("Rejected a Clerk webhook without a valid signature.")
        countWebhook("unknown", "invalid_signature")
        return sendUnauthorized()
    }

    val document =
        try {
            Json.parseToJsonElement(body)
        } catch (_: SerializationException) {
            // Signed, so it is from Clerk, but not something to do anything about
            log.warn("A Clerk webhook could not be read.")
            return sendStatus(200)
        } catch (_: IllegalArgumentException) {
            log.warn("A Clerk webhook could not be read.")
            return sendStatus(200)
        }

    // As JsonElement.TryGetProperty, which throws for what is not an object, and GetString, which throws for what is not a string
    val type = property(document, "type")
    countWebhook(type?.let { stringOf(it) }, "accepted")
    if (type != null && stringOf(type) == "user.deleted") {
        val data = property(document, "data")
        val id = data?.let { property(it, "id") }
        val clerkUserId = id?.let { stringOf(it) }
        if (!clerkUserId.isNullOrEmpty()) {
            val erased = AccountErasure(core.db, core.metrics).erase(clerkUserId)
            log.info("Clerk user was deleted, and {}.", if (erased) "their account was erased" else "there was nothing to erase")
        }
    }

    // `Send.OkAsync(ct)` of an endpoint without a response: 200 with nothing in the body
    sendStatus(200)
}

private fun property(element: JsonElement, name: String): JsonElement? {
    check(element is JsonObject) { "The requested operation requires an element of type 'Object', but the target element has type '${kindOf(element)}'." }
    return element[name]
}

private fun stringOf(element: JsonElement): String? {
    if (element is JsonNull) return null
    check(element is JsonPrimitive && element.isString) { "The requested operation requires an element of type 'String', but the target element has type '${kindOf(element)}'." }
    return element.content
}

private fun kindOf(element: JsonElement): String =
    when {
        element is JsonObject -> "Object"
        element is JsonPrimitive && element.isString -> "String"
        element is JsonNull -> "Null"
        element is JsonPrimitive && (element.content == "true") -> "True"
        element is JsonPrimitive && (element.content == "false") -> "False"
        element is JsonPrimitive -> "Number"
        else -> "Array"
    }

/** The type is only one of those Clerk has, and anything else is "other", so what is sent can't make up lines to count. */
private fun EndpointContext<NoRequest>.countWebhook(type: String?, result: String) {
    val known = type in setOf("user.created", "user.updated", "user.deleted", "session.created", "session.ended", "session.removed", "session.revoked", "unknown")
    core.metrics.webhooks.add(1, tags("type" to (if (known) type else "other"), "result" to result))
}

/** The body as it was sent, or null if it is larger than what Clerk sends. */
private suspend fun EndpointContext<NoRequest>.readBody(): String? {
    val channel = call.receiveChannel()
    val buffer = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val read = channel.readAvailable(chunk)
        if (read < 0) break
        if (buffer.size() + read > MAX_BODY_BYTES) return null
        buffer.write(chunk, 0, read)
    }

    return String(buffer.toByteArray(), Charsets.UTF_8)
}
