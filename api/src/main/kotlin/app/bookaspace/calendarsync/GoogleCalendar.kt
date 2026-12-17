package app.bookaspace.calendarsync

import app.bookaspace.options.GoogleOptions
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.appendPathSegments
import io.ktor.http.takeFrom
import io.ktor.http.withCharset
import io.ktor.http.content.TextContent
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Google refused a request, or couldn't be asked (`GoogleApiException`).
 *
 * @property statusCode The HTTP status of the answer.
 * @property reason The reason of the first error in the answer, such as `rateLimitExceeded`, if it said one.
 */
class GoogleApiException(val statusCode: Int, val reason: String?, message: String) : Exception(message) {
    /**
     * A Google refusal that will not change on another try, such as a calendar that is not shared with us.
     * Rate limits and errors on Google's side are worth trying again.
     */
    val isPermanent: Boolean
        get() =
            when (statusCode) {
                401 -> true
                404 -> true
                403 -> reason !in setOf("rateLimitExceeded", "userRateLimitExceeded", "quotaExceeded", "dailyLimitExceeded")
                else -> false
            }

    /** The event, or what the request was about, is not there (any more). */
    val isNotFoundOrGone: Boolean get() = statusCode == 404 || statusCode == 410

    val isConflict: Boolean get() = statusCode == 409
}

/**
 * The Google Calendar v3 REST API, which bookings are copied to for the organisations that connect a calendar: the three calls that are made
 * (`Events.Insert`, `Events.Update`, `Events.Delete`). The access token is for the service account in
 * [GoogleOptions], or none when [tokens] is null (what a test that fakes Google at the HTTP level has).
 */
class GoogleCalendar(private val http: HttpClient, private val tokens: ServiceAccountTokens?, private val baseUrl: String = "https://www.googleapis.com") {
    /** `Events.Insert`: adds the event, whose `id` is the one it is to have. */
    suspend fun insert(calendarId: String, event: JsonObject): JsonObject = send(HttpMethod.Post, calendarId, null, event)

    /** `Events.Update`: replaces the event, which brings back one that was deleted if the update says it is confirmed. */
    suspend fun update(calendarId: String, eventId: String, event: JsonObject): JsonObject = send(HttpMethod.Put, calendarId, eventId, event)

    /** `Events.Delete` */
    suspend fun delete(calendarId: String, eventId: String) {
        send(HttpMethod.Delete, calendarId, eventId, null)
    }

    /** Updates the event, or adds it if it is not there. An event of that ID that was removed is still there as far as Google is concerned, and an update that says it is confirmed brings it back. */
    suspend fun upsert(calendarId: String, eventId: String, event: JsonObject) {
        try {
            update(calendarId, eventId, event)
            return
        } catch (e: GoogleApiException) {
            if (!e.isNotFoundOrGone) throw e
        }

        try {
            insert(calendarId, event)
        } catch (e: GoogleApiException) {
            if (!e.isConflict) throw e
            update(calendarId, eventId, event)
        }
    }

    /** Deletes the event. One that is not there already is as good as deleted. */
    suspend fun deleteIfPresent(calendarId: String, eventId: String) {
        try {
            delete(calendarId, eventId)
        } catch (e: GoogleApiException) {
            if (!e.isNotFoundOrGone) throw e
        }
    }

    private suspend fun send(method: HttpMethod, calendarId: String, eventId: String?, body: JsonObject?): JsonObject {
        var response = sendOnce(method, calendarId, eventId, body)
        if (response.status == HttpStatusCode.Unauthorized && tokens != null) {
            // The token may have been taken back before it ran out: get another, once, as the Google client does
            tokens.invalidate()
            response = sendOnce(method, calendarId, eventId, body)
        }

        val text = response.bodyAsText()
        if (response.status.value !in 200..299) throw refusal(response.status, text)
        return if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text).jsonObject
    }

    private suspend fun sendOnce(method: HttpMethod, calendarId: String, eventId: String?, body: JsonObject?): HttpResponse {
        val token = tokens?.get()
        return http.request {
            this.method = method
            url {
                takeFrom(baseUrl)
                appendPathSegments("calendar", "v3", "calendars", calendarId, "events")
                if (eventId != null) appendPathSegments(eventId)
                parameters.append("alt", "json")
                parameters.append("prettyPrint", "false")
            }
            if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
            if (body != null) setBody(TextContent(body.toString(), ContentType.Application.Json.withCharset(Charsets.UTF_8)))
        }
    }

    /**
     * The error Google's reply says, in the form that is kept as a calendar's last error.
     */
    private fun refusal(status: HttpStatusCode, text: String): GoogleApiException {
        val error = runCatching { Json.parseToJsonElement(text).jsonObject["error"]?.jsonObject }.getOrNull()
        if (error == null) {
            return GoogleApiException(status.value, null, text.ifBlank { status.description })
        }

        val message = error["message"]?.jsonPrimitive?.contentOrNull
        val code = error["code"]?.jsonPrimitive?.contentOrNull ?: status.value.toString()
        val errors = error["errors"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
        val sb = StringBuilder("Google.Apis.Requests.RequestError\n")
        sb.append(message).append(" [").append(code).append("]\n")
        if (errors.isNotEmpty()) {
            sb.append("Errors [\n")
            for (e in errors) {
                sb.append("\tMessage[").append(e["message"]?.jsonPrimitive?.contentOrNull)
                    .append("] Location[").append(e["location"]?.jsonPrimitive?.contentOrNull ?: " - ").append(" - ")
                    .append("] Reason[").append(e["reason"]?.jsonPrimitive?.contentOrNull)
                    .append("] Domain[").append(e["domain"]?.jsonPrimitive?.contentOrNull)
                    .append("]\n")
            }
            sb.append("]\n")
        }

        return GoogleApiException(status.value, errors.firstOrNull()?.get("reason")?.jsonPrimitive?.contentOrNull, sb.toString())
    }
}

/**
 * Access tokens for the service account, by the JWT bearer grant (RFC 7523): a JWT signed with the account's key (RS256) is exchanged at the token
 * address of the key for a token that is good for an hour, which is kept until a minute before it runs out.
 *
 * @param keyJson The service account's key file.
 */
class ServiceAccountTokens(private val http: HttpClient, keyJson: String, private val clock: Clock = Clock.systemUTC()) {
    private val key = Json.parseToJsonElement(keyJson).jsonObject
    private val clientEmail = key.getValue("client_email").jsonPrimitive.content
    private val tokenUri = key["token_uri"]?.jsonPrimitive?.contentOrNull ?: "https://oauth2.googleapis.com/token"
    private val privateKey by lazy { parsePrivateKey(key.getValue("private_key").jsonPrimitive.content) }
    private val mutex = Mutex()

    @Volatile
    private var current: Pair<String, Instant>? = null

    /** A token that is good for at least another minute. */
    suspend fun get(): String {
        current?.let { (token, expires) -> if (clock.instant() < expires) return token }
        return mutex.withLock {
            current?.let { (token, expires) -> if (clock.instant() < expires) return token }
            fetch().also { current = it }.first
        }
    }

    /** Forget the token, because Google refused it. */
    fun invalidate() {
        current = null
    }

    private suspend fun fetch(): Pair<String, Instant> {
        val now = clock.instant()
        val assertion = assertion(now)
        val response = http.submitForm(tokenUri, Parameters.build { append("grant_type", GRANT_TYPE); append("assertion", assertion) })
        val text = response.bodyAsText()
        if (response.status.value !in 200..299) throw IllegalStateException("Google did not give an access token: ${response.status.value} $text")
        val body = Json.parseToJsonElement(text).jsonObject
        val token = body.getValue("access_token").jsonPrimitive.content
        val lifetime = body["expires_in"]?.jsonPrimitive?.int ?: 3600
        return token to now.plus(Duration.ofSeconds(lifetime.toLong())).minus(REFRESH_BEFORE)
    }

    private fun assertion(now: Instant): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()

        fun part(json: JsonElement) = encoder.encodeToString(json.toString().toByteArray(Charsets.UTF_8))
        val header = buildJsonObject { put("alg", "RS256"); put("typ", "JWT") }
        val claims =
            buildJsonObject {
                put("iss", clientEmail)
                put("scope", SCOPES)
                put("aud", tokenUri)
                put("iat", now.epochSecond)
                put("exp", now.epochSecond + 3600)
            }
        val signingInput = part(header) + "." + part(claims)
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(signingInput.toByteArray(Charsets.US_ASCII))
            sign()
        }
        return signingInput + "." + encoder.encodeToString(signature)
    }

    private fun parsePrivateKey(pem: String): java.security.PrivateKey {
        val base64 = pem.replace(Regex("-----[A-Z ]+-----"), "").replace(Regex("\\s"), "")
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)))
    }

    companion object {
        const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:jwt-bearer"
        const val SCOPES = "https://www.googleapis.com/auth/calendar https://www.googleapis.com/auth/calendar.events"
        private val REFRESH_BEFORE = Duration.ofMinutes(1)

        /** The tokens for the service account in the options. Throws if the credential isn't a base64 service account key file, as making the Google client did. */
        fun from(http: HttpClient, options: GoogleOptions): ServiceAccountTokens =
            ServiceAccountTokens(http, String(Base64.getDecoder().decode(options.serviceAccountJsonCredential), Charsets.UTF_8))
    }
}
