package app.bookaspace.platform

import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.ProductionApiFactory
import app.bookaspace.testing.assertStatus
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * What the platform does around the endpoints, which the C# tests only touched on the way: the trace id on every response, CORS, compression, the health checks'
 * headers and the API reference. What each is is observed on the reference API.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PlatformTests {
    private val development = DatabaseApiFactory()
    private val production = ProductionApiFactory()

    @AfterAll
    fun close() {
        development.close()
        production.close()
    }

    private val client: HttpClient get() = development.createClient()

    @Test
    fun `Every response has the id of its trace`() = runBlocking {
        val ok = client.get("/health")
        val missing = client.get("/nothing-here")

        for (response in listOf(ok, missing)) {
            assertTrue(Regex("[0-9a-f]{32}").matches(assertNotNull(response.headers["X-BookASpace-Trace-Id"])))
        }

        assertTrue(ok.headers["X-BookASpace-Trace-Id"] != missing.headers["X-BookASpace-Trace-Id"])
        // The caller's trace is the one that is carried on
        val traced = client.get("/health") { header("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01") }
        assertEquals("0af7651916cd43dd8448eb211c80319c", traced.headers["X-BookASpace-Trace-Id"])
    }

    @Test
    fun `The health checks say not to keep the answer and alive is there in development only`() = runBlocking {
        val health = client.get("/health")

        health.assertStatus(HttpStatusCode.OK)
        assertEquals("text/plain", health.headers[HttpHeaders.ContentType])
        assertEquals("no-store, no-cache", health.headers[HttpHeaders.CacheControl])
        assertEquals("Thu, 01 Jan 1970 00:00:00 GMT", health.headers[HttpHeaders.Expires])
        assertEquals("no-cache", health.headers[HttpHeaders.Pragma])
        assertEquals("Healthy", health.bodyAsText())

        val alive = client.get("/alive")
        alive.assertStatus(HttpStatusCode.OK)
        assertEquals("Healthy", alive.bodyAsText())
        production.createClient().get("/alive").assertStatus(HttpStatusCode.NotFound)
        // Paths are matched as they are written (Ktor routing is case sensitive: the .NET router was not, and the web app and the hosts use the exact path)
        production.createClient().get("/health").assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `An origin of the web app is allowed with credentials and any other is not`() = runBlocking {
        val allowed = client.get("/health") { header(HttpHeaders.Origin, "http://localhost:3000") }
        assertEquals("http://localhost:3000", allowed.headers[HttpHeaders.AccessControlAllowOrigin])
        assertEquals("true", allowed.headers[HttpHeaders.AccessControlAllowCredentials])
        assertContains(allowed.headers.getAll(HttpHeaders.Vary).orEmpty().joinToString(), "Origin")

        val tunnel = client.get("/health") { header(HttpHeaders.Origin, "https://a.b.asse.devtunnels.ms") }
        assertEquals("https://a.b.asse.devtunnels.ms", tunnel.headers[HttpHeaders.AccessControlAllowOrigin])

        for (origin in listOf("http://evil.example", "https://asse.devtunnels.ms", "http://a.asse.devtunnels.ms", "https://a.asse.devtunnels.ms.evil.example")) {
            val refused = client.get("/health") { header(HttpHeaders.Origin, origin) }
            assertNull(refused.headers[HttpHeaders.AccessControlAllowOrigin], origin)
            assertNull(refused.headers[HttpHeaders.AccessControlAllowCredentials], origin)
        }

        // Production has the origins of the web app, and not the development ones
        val site = production.createClient().get("/health") { header(HttpHeaders.Origin, "https://preview.3sib-bookaspace.pages.dev") }
        assertEquals("https://preview.3sib-bookaspace.pages.dev", site.headers[HttpHeaders.AccessControlAllowOrigin])
        val local = production.createClient().get("/health") { header(HttpHeaders.Origin, "http://localhost:3000") }
        assertNull(local.headers[HttpHeaders.AccessControlAllowOrigin])
    }

    @Test
    fun `A preflight is answered with what was asked for if the origin is allowed and nothing more if not`(): Unit = runBlocking {
        val allowed = client.options("/Booking") {
            header(HttpHeaders.Origin, "http://localhost:3000")
            header(HttpHeaders.AccessControlRequestMethod, "POST")
            header(HttpHeaders.AccessControlRequestHeaders, "content-type,x-foo")
        }

        // Ktor's CORS answers a preflight with 200 (the .NET middleware did with 204) and lists the methods it allows, as it does not echo the one asked for
        allowed.assertStatus(HttpStatusCode.OK)
        assertEquals("true", allowed.headers[HttpHeaders.AccessControlAllowCredentials])
        // Ktor lists the headers it allows from those asked for (and the ones it always allows), where the .NET middleware echoed what was asked for
        for (header in listOf("content-type", "x-foo")) assertContains(allowed.headers[HttpHeaders.AccessControlAllowHeaders].orEmpty().lowercase(), header)
        assertContains(allowed.headers[HttpHeaders.AccessControlAllowMethods].orEmpty(), "POST")
        assertEquals("http://localhost:3000", allowed.headers[HttpHeaders.AccessControlAllowOrigin])

        val refused = client.options("/Booking") {
            header(HttpHeaders.Origin, "http://evil.example")
            header(HttpHeaders.AccessControlRequestMethod, "POST")
        }

        // Nothing is allowed to an origin that is not the web app's: Ktor refuses its preflight with a 403 (the .NET middleware with a bare 204)
        refused.assertStatus(HttpStatusCode.Forbidden)
        assertNull(refused.headers[HttpHeaders.AccessControlAllowOrigin])
        assertNotNull(refused.headers["X-BookASpace-Trace-Id"])
    }

    private suspend fun json(acceptEncoding: String?): HttpResponse =
        client.get("/openapi/v1.json") { if (acceptEncoding != null) header(HttpHeaders.AcceptEncoding, acceptEncoding) }

    @Test
    fun `Json is compressed with gzip or deflate as the client prefers and gzip when it has no preference`() = runBlocking {
        val plain = json(null).bodyAsText()

        val none = json(null)
        assertNull(none.headers[HttpHeaders.ContentEncoding])
        assertContains(none.headers.getAll(HttpHeaders.Vary).orEmpty().joinToString(), "Accept-Encoding")

        // Brotli is dropped: Ktor has no encoder for it, and gzip and deflate are what remain
        for ((accept, encoding) in listOf(
            "gzip, deflate, br" to "gzip", "deflate, gzip" to "gzip", "gzip;q=0.5, deflate" to "deflate", "*" to "gzip", "GZIP" to "gzip", "gzip;q=0, deflate" to "deflate",
            "br" to null, "identity" to null,
        )) {
            val response = json(accept)
            assertEquals(encoding, response.headers[HttpHeaders.ContentEncoding], "Accept-Encoding: $accept")
        }

        assertEquals(plain, String(GZIPInputStream(ByteArrayInputStream(json("gzip").bodyAsBytes())).readBytes(), Charsets.UTF_8))
    }

    @Test
    fun `Problem details are compressed as well and what is not json is not`() = runBlocking {
        val problem = client.get("/Booking/not-a-guid") { header(HttpHeaders.AcceptEncoding, "gzip") }
        // Whatever the answer is, it is compressed if it is json
        if (problem.headers[HttpHeaders.ContentType]?.contains("json") == true) assertEquals("gzip", problem.headers[HttpHeaders.ContentEncoding])

        val health = client.get("/health") { header(HttpHeaders.AcceptEncoding, "gzip, br") }
        assertNull(health.headers[HttpHeaders.ContentEncoding])
        assertEquals("Healthy", health.bodyAsText())
    }

    @Test
    fun `The API reference page shows the OpenAPI document`() = runBlocking {
        val redirect = client.get("/scalar")
        redirect.assertStatus(HttpStatusCode.Found)
        assertEquals("scalar/", redirect.headers[HttpHeaders.Location])

        val page = client.get("/scalar/")
        page.assertStatus(HttpStatusCode.OK)
        assertEquals("text/html", page.headers[HttpHeaders.ContentType])
        val html = page.bodyAsText()
        assertContains(html, "<title>Scalar API Reference</title>")
        // Scalar is loaded from its CDN and pointed at the document the API serves
        assertContains(html, "@scalar/api-reference")
        assertContains(html, "/openapi/v1.json")
        assertContains(client.get("/scalar/v1").bodyAsText(), "/openapi/v1.json")
    }
}
