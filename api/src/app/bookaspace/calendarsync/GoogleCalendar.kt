package app.bookaspace.calendarsync

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.HttpClient
import io.ktor.client.call.body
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
import io.ktor.http.contentType
import io.ktor.http.takeFrom
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyFactory
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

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

/** The start or end of an event: the moment as it is on the clocks of the zone, and the zone's name. */
@Serializable
class EventTime(val dateTime: String, val timeZone: String)

/** The parts of a Calendar v3 event that are written: `id` is the one the event is to have. */
@Serializable
class CalendarEvent(
    val id: String,
    val status: String = "confirmed",
    val summary: String? = null,
    val location: String? = null,
    val description: String? = null,
    val start: EventTime? = null,
    val end: EventTime? = null,
)

/** What Google answers when it refuses: `{"error": {"code": 403, "message": "...", "errors": [{"message", "location", "reason", "domain"}]}}`. */
@Serializable
private class ErrorReply(val error: ErrorBody? = null)

@Serializable
private class ErrorBody(val code: Int? = null, val message: String? = null, val errors: List<ErrorDetail> = emptyList())

@Serializable
private class ErrorDetail(val message: String? = null, val location: String? = null, val reason: String? = null, val domain: String? = null)

private val errorJson = Json { ignoreUnknownKeys = true }

/**
 * The Google Calendar v3 REST API, which bookings are copied to for the organisations that connect a calendar: the three calls that are made
 * (`Events.Insert`, `Events.Update`, `Events.Delete`). The access token is for the service account in
 * [GoogleOptions], or none when [tokens] is null (what a test that fakes Google at the HTTP level has).
 */
class GoogleCalendar(private val http: HttpClient, private val tokens: ServiceAccountTokens?, private val baseUrl: String = "https://www.googleapis.com") {
    /** `Events.Insert`: adds the event, whose `id` is the one it is to have. */
    suspend fun insert(calendarId: String, event: CalendarEvent) = send(HttpMethod.Post, calendarId, null, event)

    /** `Events.Update`: replaces the event, which brings back one that was deleted if the update says it is confirmed. */
    suspend fun update(calendarId: String, eventId: String, event: CalendarEvent) = send(HttpMethod.Put, calendarId, eventId, event)

    /** `Events.Delete` */
    suspend fun delete(calendarId: String, eventId: String) {
        send(HttpMethod.Delete, calendarId, eventId, null)
    }

    /** Updates the event, or adds it if it is not there. An event of that ID that was removed is still there as far as Google is concerned, and an update that says it is confirmed brings it back. */
    suspend fun upsert(calendarId: String, eventId: String, event: CalendarEvent) {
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

    private suspend fun send(method: HttpMethod, calendarId: String, eventId: String?, body: CalendarEvent?) {
        var response = sendOnce(method, calendarId, eventId, body)
        if (response.status == HttpStatusCode.Unauthorized && tokens != null) {
            // The token may have been taken back before it ran out: get another, once, as the Google client does
            tokens.invalidate()
            response = sendOnce(method, calendarId, eventId, body)
        }

        if (response.status.value !in 200..299) throw refusal(response.status, response.bodyAsText())
    }

    private suspend fun sendOnce(method: HttpMethod, calendarId: String, eventId: String?, body: CalendarEvent?): HttpResponse {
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
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
    }

    /**
     * The error Google's reply says, in the form that is kept as a calendar's last error.
     */
    private fun refusal(status: HttpStatusCode, text: String): GoogleApiException {
        val error = runCatching { errorJson.decodeFromString<ErrorReply>(text).error }.getOrNull()
        if (error == null) {
            return GoogleApiException(status.value, null, text.ifBlank { status.description })
        }

        val sb = StringBuilder("Google.Apis.Requests.RequestError\n")
        sb.append(error.message).append(" [").append(error.code ?: status.value).append("]\n")
        if (error.errors.isNotEmpty()) {
            sb.append("Errors [\n")
            for (e in error.errors) {
                sb.append("\tMessage[").append(e.message).append("] Location[").append(e.location ?: " - ").append(" - ").append("] Reason[").append(e.reason)
                    .append("] Domain[").append(e.domain).append("]\n")
            }
            sb.append("]\n")
        }

        return GoogleApiException(status.value, error.errors.firstOrNull()?.reason, sb.toString())
    }
}

/** The parts of the service account's key file that are used. */
@Serializable
private class ServiceAccountKey(
    @SerialName("client_email") val clientEmail: String,
    @SerialName("private_key") val privateKey: String,
    @SerialName("token_uri") val tokenUri: String = "https://oauth2.googleapis.com/token",
)

@Serializable
private class TokenReply(@SerialName("access_token") val accessToken: String, @SerialName("expires_in") val expiresIn: Long = 3600)

/**
 * Access tokens for the service account, by the JWT bearer grant (RFC 7523): a JWT signed with the account's key (RS256, by `com.auth0.jwt`) is exchanged at the token
 * address of the key for a token that is good for an hour, which is kept until a minute before it runs out.
 *
 * @param keyJson The service account's key file.
 */
class ServiceAccountTokens(private val http: HttpClient, keyJson: String, private val clock: Clock = Clock.systemUTC()) {
    private val key = errorJson.decodeFromString<ServiceAccountKey>(keyJson)
    private val privateKey by lazy { parsePrivateKey(key.privateKey) }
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
        val response = http.submitForm(
            key.tokenUri,
            Parameters.build {
                append("grant_type", GRANT_TYPE)
                append("assertion", assertion(now))
            },
        )
        if (response.status.value !in 200..299) throw IllegalStateException("Google did not give an access token: ${response.status.value} ${response.bodyAsText()}")
        val reply = response.body<TokenReply>()
        return reply.accessToken to now.plusSeconds(reply.expiresIn).minus(REFRESH_BEFORE)
    }

    /** The JWT that asks for a token: signed with the account's key (RS256), and good for an hour. */
    private fun assertion(now: Instant): String = JWT.create()
        .withIssuer(key.clientEmail)
        .withClaim("scope", SCOPES)
        .withAudience(key.tokenUri)
        .withIssuedAt(now)
        .withExpiresAt(now.plusSeconds(3600))
        .sign(Algorithm.RSA256(null, privateKey))

    private fun parsePrivateKey(pem: String): RSAPrivateKey {
        val base64 = pem.replace(Regex("-----[A-Z ]+-----"), "").replace(Regex("\\s"), "")
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64))) as RSAPrivateKey
    }

    companion object {
        const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:jwt-bearer"
        const val SCOPES = "https://www.googleapis.com/auth/calendar https://www.googleapis.com/auth/calendar.events"
        private val REFRESH_BEFORE = Duration.ofMinutes(1)

        /** The tokens for the service account in the options. Throws if the credential isn't a base64 service account key file, as making the Google client did. */
        fun from(http: HttpClient, options: GoogleOptions): ServiceAccountTokens = ServiceAccountTokens(http, String(Base64.getDecoder().decode(options.serviceAccountJsonBase64), Charsets.UTF_8))
    }
}
