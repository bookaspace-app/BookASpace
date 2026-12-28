package app.bookaspace.platform

import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** How often each thing can be done, and whose address is believed when the API is behind a proxy: only when `TRUST_PROXY_HEADERS` is on. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RateLimitTests {
    private val factory = limited()
    private val factories = mutableListOf(factory)

    @AfterAll
    fun close() = factories.forEach { it.close() }

    private fun limited(configure: ClerkApiFactory.() -> Unit = {}) = ClerkApiFactory().also { it.configure() }

    private suspend fun tryToMakeAnOrganization(client: HttpClient): HttpResponse = client.postJson("/tenants", """{"name":"x","slug":"!"}""")

    private suspend fun webhook(from: ClerkApiFactory, forwardedFor: String?): HttpResponse =
        from.createClient().post("/webhooks/clerk") {
            contentType(ContentType.Application.Json)
            setBody("{}")
            if (forwardedFor != null) header("X-Forwarded-For", forwardedFor)
        }

    @Test
    fun `Somebody who asks too often is told to wait and others are not affected`() = runBlocking {
        val busy = factory.clientFor(ClerkApiFactory.newUserId())
        val other = factory.clientFor(ClerkApiFactory.newUserId())

        repeat(10) {
            tryToMakeAnOrganization(busy).assertStatus(HttpStatusCode.BadRequest)
        }

        val limited = tryToMakeAnOrganization(busy)

        limited.assertStatus(HttpStatusCode.TooManyRequests)
        assertTrue((limited.headers[HttpHeaders.RetryAfter]?.toDoubleOrNull() ?: 0.0) > 0)
        assertTrue(limited.bodyAsText().contains("rate-limited"))
        tryToMakeAnOrganization(other).assertStatus(HttpStatusCode.BadRequest)
        // What isn't limited is not, however much they have done
        busy.get("/me").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Looking at and using links to join and to claim share a limit for each person`() = runBlocking {
        val person = factory.clientFor(ClerkApiFactory.newUserId())
        val other = factory.clientFor(ClerkApiFactory.newUserId())

        repeat(10) {
            person.get("/invites/${"a".repeat(43)}").assertStatus(HttpStatusCode.NotFound)
            person.postJson("/invites/${"a".repeat(43)}/accept", "{}").assertStatus(HttpStatusCode.NotFound)
            person.get("/claims/no-such-organization").assertStatus(HttpStatusCode.NotFound)
        }

        person.post("/claims/no-such-organization/start").assertStatus(HttpStatusCode.TooManyRequests)
        person.get("/invites/${"b".repeat(43)}").assertStatus(HttpStatusCode.TooManyRequests)
        other.get("/invites/${"b".repeat(43)}").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `Making links for telegram is limited for each person`() = runBlocking {
        val person = factory.clientFor(ClerkApiFactory.newUserId())

        repeat(20) {
            person.post("/me/telegram/link").assertStatus(HttpStatusCode.OK)
        }

        person.post("/me/telegram/link").assertStatus(HttpStatusCode.TooManyRequests)
        person.get("/me/telegram").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Behind a proxy that is trusted each client it forwards is counted on its own`() = runBlocking {
        val behindProxy = limited { useSetting("bookaspace.trustProxyHeaders", "true") }.also { factories += it }

        repeat(120) {
            // What is before the last address is what the client said, and is not believed
            webhook(behindProxy, "198.51.100.${it + 1}, 203.0.113.9").assertStatus(HttpStatusCode.Unauthorized)
        }

        webhook(behindProxy, "203.0.113.9").assertStatus(HttpStatusCode.TooManyRequests)
        // Another client through the same proxy is not affected by the first
        webhook(behindProxy, "203.0.113.10").assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Without the setting a header cannot say who somebody is`() = runBlocking {
        // Each says they are somebody else, and they are all the same address
        for (i in 0 until 120) {
            webhook(factory, "203.0.113.${i + 20}").assertStatus(HttpStatusCode.Unauthorized)
        }

        webhook(factory, "203.0.113.99").assertStatus(HttpStatusCode.TooManyRequests)
    }

    @Test
    fun `Nothing is limited when limits are turned off`() = runBlocking {
        val unlimited = limited { useSetting("bookaspace.rateLimits", "false") }.also { factories += it }
        val person = unlimited.clientFor(ClerkApiFactory.newUserId())

        repeat(15) {
            tryToMakeAnOrganization(person).assertStatus(HttpStatusCode.BadRequest)
        }
    }
}
