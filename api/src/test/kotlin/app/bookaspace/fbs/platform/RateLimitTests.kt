package app.bookaspace.fbs.platform

import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.postJson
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

/** How often each thing can be done, and whose address is believed when the API is behind a proxy. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RateLimitTests {
    private val factory = limited()
    private val factories = mutableListOf(factory)

    @AfterAll
    fun close() = factories.forEach { it.close() }

    /**
     * Three of each, in a minute, and the address of the connection a request came over is the one in the `X-Test-Remote-Ip` header, as a test client
     * can't choose it (the C# `RemoteAddressFilter`).
     */
    private fun limited(configure: ClerkFbsApiFactory.() -> Unit = {}) =
        ClerkFbsApiFactory().also { factory ->
            for (policy in listOf("create-organization", "join", "link-telegram", "webhook")) {
                factory.useSetting("RateLimits:Limits:$policy:PermitLimit", "3")
                factory.useSetting("RateLimits:Limits:$policy:WindowSeconds", "60")
            }

            factory.remoteAddress = { call -> call.request.headers["X-Test-Remote-Ip"] }
            factory.configure()
        }

    private suspend fun tryToMakeAnOrganization(client: HttpClient): HttpResponse = client.postJson("/Tenants", """{"name":"x","slug":"!"}""")

    private suspend fun webhook(remote: String, forwardedFor: String?): HttpResponse =
        factory.createClient().post("/webhooks/clerk") {
            contentType(ContentType.Application.Json)
            setBody("{}")
            header("X-Test-Remote-Ip", remote)
            if (forwardedFor != null) header("X-Forwarded-For", forwardedFor)
        }

    @Test
    fun `Somebody who asks too often is told to wait and others are not affected`() = runBlocking {
        val busy = factory.clientFor(ClerkFbsApiFactory.newUserId())
        val other = factory.clientFor(ClerkFbsApiFactory.newUserId())

        repeat(3) {
            tryToMakeAnOrganization(busy).assertStatus(HttpStatusCode.BadRequest)
        }

        val limited = tryToMakeAnOrganization(busy)

        limited.assertStatus(HttpStatusCode.TooManyRequests)
        assertTrue((limited.headers[HttpHeaders.RetryAfter]?.toDoubleOrNull() ?: 0.0) > 0)
        assertTrue(limited.bodyAsText().contains("rate-limited"))
        tryToMakeAnOrganization(other).assertStatus(HttpStatusCode.BadRequest)
        // What isn't limited is not, however much they have done
        busy.get("/Me").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Looking at and using links to join and to claim share a limit for each person`() = runBlocking {
        val person = factory.clientFor(ClerkFbsApiFactory.newUserId())
        val other = factory.clientFor(ClerkFbsApiFactory.newUserId())

        person.get("/Invites/${"a".repeat(43)}").assertStatus(HttpStatusCode.NotFound)
        person.postJson("/Invites/${"a".repeat(43)}/Accept", "{}").assertStatus(HttpStatusCode.NotFound)
        person.get("/Claims/no-such-organization").assertStatus(HttpStatusCode.NotFound)

        person.post("/Claims/no-such-organization/Start").assertStatus(HttpStatusCode.TooManyRequests)
        person.get("/Invites/${"b".repeat(43)}").assertStatus(HttpStatusCode.TooManyRequests)
        other.get("/Invites/${"b".repeat(43)}").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `Making links for telegram is limited for each person`() = runBlocking {
        val person = factory.clientFor(ClerkFbsApiFactory.newUserId())

        repeat(3) {
            person.post("/Me/Telegram/Link").assertStatus(HttpStatusCode.OK)
        }

        person.post("/Me/Telegram/Link").assertStatus(HttpStatusCode.TooManyRequests)
        person.get("/Me/Telegram").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `Behind a proxy in a private range each client it forwards is counted on its own`() = runBlocking {
        repeat(3) {
            webhook("10.0.0.5", "203.0.113.9").assertStatus(HttpStatusCode.Unauthorized)
        }

        webhook("10.0.0.5", "203.0.113.9").assertStatus(HttpStatusCode.TooManyRequests)
        // Another client through the same proxy, who is not affected by the first, and the proxy itself, who has not been counted
        webhook("10.0.0.5", "203.0.113.10").assertStatus(HttpStatusCode.Unauthorized)
        webhook("10.0.0.5", null).assertStatus(HttpStatusCode.Unauthorized)
        webhook("172.20.1.1", "203.0.113.9").assertStatus(HttpStatusCode.TooManyRequests)
    }

    @Test
    fun `Somebody who reaches the api directly cannot say who they are with a header`() = runBlocking {
        // Each says they are somebody else, and they are all the same address
        for (i in 0 until 3) {
            webhook("198.51.100.7", "203.0.113.${i + 20}").assertStatus(HttpStatusCode.Unauthorized)
        }

        webhook("198.51.100.7", "203.0.113.99").assertStatus(HttpStatusCode.TooManyRequests)
        webhook("198.51.100.8", "203.0.113.99").assertStatus(HttpStatusCode.Unauthorized)
    }

    @Test
    fun `Nothing is limited when limits are turned off`() = runBlocking {
        val unlimited = limited { useSetting("RateLimits:Enabled", "false") }.also { factories += it }
        val person = unlimited.clientFor(ClerkFbsApiFactory.newUserId())

        repeat(15) {
            tryToMakeAnOrganization(person).assertStatus(HttpStatusCode.BadRequest)
        }
    }

    @Test
    fun `The limits that are set without being configured are ones that normal use does not reach`() = runBlocking {
        ClerkFbsApiFactory().use { normal ->
            val person = normal.clientFor(ClerkFbsApiFactory.newUserId())

            // Ten organisations an hour, and a lot of looking at links, which is far more than anybody needs
            repeat(10) {
                tryToMakeAnOrganization(person).assertStatus(HttpStatusCode.BadRequest)
            }

            tryToMakeAnOrganization(person).assertStatus(HttpStatusCode.TooManyRequests)
            repeat(25) {
                person.get("/Claims/none").assertStatus(HttpStatusCode.NotFound)
            }
        }
    }
}
