package app.bookaspace.calendarsync

import app.bookaspace.app.HttpClients
import app.bookaspace.calendarsync.GoogleOptions
import app.bookaspace.testing.FakeGoogle
import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** What the Kotlin client of the Google Calendar API sends, and how it signs in as the service account (no C# counterpart: the Google .NET client did both). */
class GoogleCalendarTests {
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun keyJson(): String {
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keyPair.private.encoded) + "\n-----END PRIVATE KEY-----\n"
        return buildJsonObject {
            put("type", "service_account")
            put("client_email", "bookaspace@project.iam.gserviceaccount.com")
            put("private_key", pem)
            put("token_uri", "https://oauth2.googleapis.com/token")
        }.toString()
    }

    private class MovableClock(var now: Instant) : Clock() {
        override fun getZone() = ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId?): Clock = this

        override fun instant(): Instant = now
    }

    @Test
    fun `The token request is a JWT signed with the key of the service account, and the token is kept until shortly before it runs out`() = runBlocking {
        val google = FakeGoogle()
        google.tokenLifetimeSeconds = 3600
        val clock = MovableClock(Instant.parse("2026-01-01T00:00:00Z"))
        HttpClients.create(google.engine).use { http ->
            val tokens = ServiceAccountTokens(http, keyJson(), clock)

            assertEquals("fake-access-token", tokens.get())
            assertEquals("fake-access-token", tokens.get())
            assertEquals(1, google.tokenRequests.size)

            val request = google.tokenRequests.single()
            assertEquals(ServiceAccountTokens.GRANT_TYPE, request["grant_type"])
            val (header, claims, signature) = request["assertion"]!!.split('.')
            val decoder = Base64.getUrlDecoder()
            assertEquals("RS256", Json.parseToJsonElement(String(decoder.decode(header))).jsonObject.getValue("alg").jsonPrimitive.content)
            val claimObject = Json.parseToJsonElement(String(decoder.decode(claims))).jsonObject
            assertEquals("bookaspace@project.iam.gserviceaccount.com", claimObject.getValue("iss").jsonPrimitive.content)
            assertEquals(ServiceAccountTokens.SCOPES, claimObject.getValue("scope").jsonPrimitive.content)
            assertEquals("https://oauth2.googleapis.com/token", claimObject.getValue("aud").jsonPrimitive.content)
            assertEquals(clock.now.epochSecond, claimObject.getValue("iat").jsonPrimitive.content.toLong())
            assertEquals(clock.now.epochSecond + 3600, claimObject.getValue("exp").jsonPrimitive.content.toLong())
            val verified = Signature.getInstance("SHA256withRSA").run {
                initVerify(keyPair.public)
                update("$header.$claims".toByteArray())
                verify(decoder.decode(signature))
            }
            assertTrue(verified)

            // Still good a little before it runs out, and replaced after
            clock.now = clock.now.plus(Duration.ofMinutes(58))
            tokens.get()
            assertEquals(1, google.tokenRequests.size)
            clock.now = clock.now.plus(Duration.ofMinutes(2))
            tokens.get()
            assertEquals(2, google.tokenRequests.size)
        }
    }

    @Test
    fun `Calls are made as the Google client made them, with the token`() = runBlocking {
        val google = FakeGoogle()
        HttpClients.create(google.engine).use { http ->
            val calendar = GoogleCalendar(http, ServiceAccountTokens(http, keyJson()))
            val event = CalendarEvent("abc123", summary = "Hello")

            calendar.insert("someone@group.calendar.google.com", event)
            calendar.update("someone@group.calendar.google.com", "abc123", event)
            calendar.delete("someone@group.calendar.google.com", "abc123")

            val requests = google.requests.toList()
            assertEquals(listOf(HttpMethod.Post, HttpMethod.Put, HttpMethod.Delete), requests.map { it.method })
            assertEquals(
                listOf(
                    "calendar/v3/calendars/someone@group.calendar.google.com/events",
                    "calendar/v3/calendars/someone@group.calendar.google.com/events/abc123",
                    "calendar/v3/calendars/someone@group.calendar.google.com/events/abc123",
                ),
                requests.map { it.path },
            )
            assertEquals(listOf("Bearer fake-access-token").let { it + it + it }, google.authorizations.toList())
            assertEquals(1, google.tokenRequests.size)
            assertTrue(google.events("someone@group.calendar.google.com").isEmpty())
        }
    }

    @Test
    fun `A refusal says what Google said, and which are permanent`() = runBlocking {
        val google = FakeGoogle()
        google.forbiddenCalendars.add("forbidden")
        google.rateLimitedCalendars.add("limited")
        google.failingCalendars.add("failing")
        HttpClients.create(google.engine).use { http ->
            val calendar = GoogleCalendar(http, null)
            val event = CalendarEvent("abc123")

            val forbidden = assertFailsWith<GoogleApiException> { calendar.insert("forbidden", event) }
            assertEquals(403, forbidden.statusCode)
            assertEquals("forbidden", forbidden.reason)
            assertTrue(forbidden.isPermanent)
            assertTrue(forbidden.message!!.contains("Forbidden [403]"))

            assertTrue(!assertFailsWith<GoogleApiException> { calendar.insert("limited", event) }.isPermanent)
            assertTrue(!assertFailsWith<GoogleApiException> { calendar.insert("failing", event) }.isPermanent)
            assertTrue(assertFailsWith<GoogleApiException> { calendar.update("other", "missing", event) }.isNotFoundOrGone)
            calendar.insert("other", event)
            assertTrue(assertFailsWith<GoogleApiException> { calendar.insert("other", event) }.isConflict)
            calendar.delete("other", "abc123")
            assertTrue(assertFailsWith<GoogleApiException> { calendar.delete("other", "abc123") }.isNotFoundOrGone)
        }
    }

    @Test
    fun `The email to share a calendar with is the one of the service account, and none when the credential is not one`() {
        fun email(credential: String) = CalendarConnector.serviceAccountEmail(GoogleOptions(credential))
        assertEquals("bookaspace@project.iam.gserviceaccount.com", email(Base64.getEncoder().encodeToString(keyJson().toByteArray())))
        assertNull(email("unused"))
        assertNull(email(Base64.getEncoder().encodeToString("[1]".toByteArray())))
        assertNull(email(Base64.getEncoder().encodeToString("""{"client_email":5}""".toByteArray())))
    }
}
