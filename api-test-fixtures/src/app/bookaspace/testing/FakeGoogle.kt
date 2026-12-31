package app.bookaspace.testing

import app.bookaspace.endpoints.booking.PhoneBooking
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.GZIPInputStream

/**
 * In-memory stand-in for the Google Calendar REST API, which bookings are copied to. It is the engine of the application's Google client ([engine]).
 *
 * It also answers the service account's token request (`POST /token`, [tokenRequests]) for the tests of the access tokens.
 */
class FakeGoogle {
    private val lock = Any()
    private val calendars = HashMap<String, LinkedHashMap<String, StoredEvent>>()

    /** Calendars that answer every request as if Google had a problem, so it is worth trying again. */
    val failingCalendars: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Calendars that answer every request as if they weren't shared with us, which trying again won't change. */
    val forbiddenCalendars: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Calendars that answer every request as if we were asking too often. */
    val rateLimitedCalendars: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** How long each request takes, to stand in for the round trip to Google. */
    @Volatile
    var latency: Duration = Duration.ZERO

    /** Every request received, oldest first. */
    val requests = ConcurrentLinkedQueue<Request>()

    /** The form of every token request received, oldest first. */
    val tokenRequests = ConcurrentLinkedQueue<Parameters>()

    /** The `Authorization` header of every calendar request, oldest first (null where there was none). */
    val authorizations = ConcurrentLinkedQueue<String>()

    /** The token that is given for a token request, and for how many seconds it is good. */
    @Volatile
    var accessToken: String = "fake-access-token"

    @Volatile
    var tokenLifetimeSeconds: Int = 3600

    fun events(calendarId: String): List<JsonObject> = synchronized(lock) { calendar(calendarId).values.filter { !it.deleted }.map { it.body } }

    /** Adds or replaces a booking's events in both calendars, as the version before the database kept them there. */
    fun addBooking(booking: PhoneBooking) {
        synchronized(lock) {
            for (calendarId in listOf(MAIN_CALENDAR, CARBON_COPY_CALENDAR)) {
                store(
                    calendarId,
                    buildJsonObject {
                        put("id", booking.id.toString().replace("-", ""))
                        put("status", "confirmed")
                        put("summary", booking.title)
                        put("start", buildJsonObject { put("dateTime", rfc3339(booking.startDateTime!!)) })
                        put("end", buildJsonObject { put("dateTime", rfc3339(booking.endDateTime!!)) })
                    },
                )
            }
        }
    }

    /** Adds or replaces an event in [calendarId], as one that was there already. */
    fun addEvent(calendarId: String, id: UUID, summary: String, start: OffsetDateTime, end: OffsetDateTime) {
        synchronized(lock) {
            store(
                calendarId,
                buildJsonObject {
                    put("id", id.toString().replace("-", ""))
                    put("status", "confirmed")
                    put("summary", summary)
                    put("start", buildJsonObject { put("dateTime", rfc3339(start)) })
                    put("end", buildJsonObject { put("dateTime", rfc3339(end)) })
                },
            )
        }
    }

    /** Removes a booking's event from one calendar, as if it was deleted by hand there. */
    fun removeEvent(calendarId: String, id: UUID) {
        synchronized(lock) { delete(calendarId, id.toString().replace("-", "")) }
    }

    private fun calendar(calendarId: String): LinkedHashMap<String, StoredEvent> = calendars.getOrPut(calendarId) { LinkedHashMap() }

    private fun store(calendarId: String, body: JsonObject) {
        calendar(calendarId)[body.getValue("id").jsonPrimitive.content] = StoredEvent(body, false)
    }

    private fun delete(calendarId: String, eventId: String): Boolean {
        val calendar = calendar(calendarId)
        val existing = calendar[eventId]
        if (existing == null || existing.deleted) return false
        calendar[eventId] = existing.copy(deleted = true)
        return true
    }

    private suspend fun handle(request: HttpRequestData): Reply {
        val segments = request.url.encodedPath.split('/').filter { it.isNotEmpty() }.map { URLDecoder.decode(it.replace("+", "%2B"), Charsets.UTF_8) }
        val method = request.method

        if (method == HttpMethod.Post && segments == listOf("token")) {
            tokenRequests.add(Parameters.build { io.ktor.http.parseQueryString(request.body.toByteArray().toString(Charsets.UTF_8)).forEach { k, v -> appendAll(k, v) } })
            return json(
                HttpStatusCode.OK,
                buildJsonObject {
                    put("access_token", accessToken)
                    put("token_type", "Bearer")
                    put("expires_in", tokenLifetimeSeconds)
                },
            )
        }

        requests.add(Request(method, segments.joinToString("/"), request.url.parameters))
        authorizations.add(request.headers[HttpHeaders.Authorization] ?: "")

        val latency = latency
        if (latency > Duration.ZERO) delay(latency.toMillis())

        val bodyBytes = request.body.toByteArray()
        val body =
            if (bodyBytes.isEmpty()) {
                null
            } else {
                val stream = if (request.headers[HttpHeaders.ContentEncoding]?.contains("gzip") == true) GZIPInputStream(ByteArrayInputStream(bodyBytes)) else ByteArrayInputStream(bodyBytes)
                stream.readBytes().toString(Charsets.UTF_8)
            }
        return synchronized(lock) { handle(method, segments, body) }
    }

    // /calendar/v3/calendars/{calendarId}/events[/{eventId}]
    private fun handle(method: HttpMethod, segments: List<String>, body: String?): Reply {
        if (segments.size >= 5 && segments[0] == "calendar" && segments[1] == "v3" && segments[2] == "calendars" && segments[4] == "events") {
            val calendarId = segments[3]
            if (calendarId in failingCalendars) return error(HttpStatusCode.InternalServerError, "Backend Error", "backendError")
            if (calendarId in forbiddenCalendars) return error(HttpStatusCode.Forbidden, "Forbidden", "forbidden")
            if (calendarId in rateLimitedCalendars) return error(HttpStatusCode.Forbidden, "Rate Limit Exceeded", "rateLimitExceeded")

            val calendar = calendar(calendarId)
            val eventId = if (segments.size > 5) segments[5] else null

            if (eventId == null && method == HttpMethod.Post) {
                val event = Json.parseToJsonElement(body!!).jsonObject
                // As with the real API, an ID that has been used can't be inserted again, even if what used it was deleted
                val insertedId = event["id"]?.jsonPrimitive?.contentOrNull
                if (insertedId != null && calendar.containsKey(insertedId)) {
                    return error(HttpStatusCode.Conflict, "The requested identifier already exists.", "duplicate")
                }

                val stored = JsonObject(event + ("status" to JsonPrimitive("confirmed")))
                store(calendarId, stored)
                return json(HttpStatusCode.OK, stored)
            }

            if (eventId != null && method == HttpMethod.Put) {
                val existing = calendar[eventId] ?: return error(HttpStatusCode.NotFound, "Not Found")

                // What was deleted can't be found, or brought back with an update that says it is confirmed
                val event = Json.parseToJsonElement(body!!).jsonObject
                if (existing.deleted && event["status"]?.jsonPrimitive?.contentOrNull != "confirmed") {
                    return error(HttpStatusCode.NotFound, "Not Found")
                }

                val stored = JsonObject(event + ("status" to JsonPrimitive("confirmed")))
                store(calendarId, stored)
                return json(HttpStatusCode.OK, stored)
            }

            if (eventId != null && method == HttpMethod.Delete) {
                val existing = calendar[eventId]
                if (existing != null && existing.deleted) return error(HttpStatusCode.Gone, "Resource has been deleted")

                return if (delete(calendarId, eventId)) {
                    Reply(HttpStatusCode.NoContent, "")
                } else {
                    error(HttpStatusCode.NotFound, "Not Found")
                }
            }
        }

        return error(HttpStatusCode.NotImplemented, "$method ${segments.joinToString("/")} is not faked")
    }

    /** What the Google client asked for: the method, the path without its slashes at the ends and with its segments unescaped, and the query. */
    data class Request(val method: HttpMethod, val path: String, val query: Parameters)

    private data class StoredEvent(val body: JsonObject, val deleted: Boolean)

    private class Reply(val status: HttpStatusCode, val body: String)

    private fun json(status: HttpStatusCode, body: JsonElement) = Reply(status, body.toString())

    private fun error(status: HttpStatusCode, message: String, reason: String? = null) = json(
        status,
        buildJsonObject {
            put(
                "error",
                buildJsonObject {
                    put("code", status.value)
                    put("message", message)
                    put(
                        "errors",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("message", message)
                                    put("reason", reason ?: "error")
                                },
                            ),
                        ),
                    )
                },
            )
        },
    )

    val engine: HttpClientEngine = MockEngine { request ->
        val reply = handle(request)
        respond(reply.body, reply.status, headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8"))
    }

    companion object {
        const val MAIN_CALENDAR = "main-calendar"
        const val CARBON_COPY_CALENDAR = "carbon-copy-calendar"

        private fun rfc3339(value: OffsetDateTime): String = value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx"))
    }
}
