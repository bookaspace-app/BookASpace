package app.bookaspace.fbs.platform

import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.ProductionFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import com.aayushatharva.brotli4j.Brotli4jLoader
import com.aayushatharva.brotli4j.decoder.Decoder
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
    private val development = DatabaseFbsApiFactory()
    private val production = ProductionFbsApiFactory()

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
            assertTrue(Regex("[0-9a-f]{32}").matches(assertNotNull(response.headers["X-Fbs-Trace-Id"])))
        }

        assertTrue(ok.headers["X-Fbs-Trace-Id"] != missing.headers["X-Fbs-Trace-Id"])
        // The caller's trace is the one that is carried on
        val traced = client.get("/health") { header("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01") }
        assertEquals("0af7651916cd43dd8448eb211c80319c", traced.headers["X-Fbs-Trace-Id"])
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
        production.createClient().get("/HEALTH").assertStatus(HttpStatusCode.OK)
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
        val site = production.createClient().get("/health") { header(HttpHeaders.Origin, "https://preview.3sib-fbs.pages.dev") }
        assertEquals("https://preview.3sib-fbs.pages.dev", site.headers[HttpHeaders.AccessControlAllowOrigin])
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

        allowed.assertStatus(HttpStatusCode.NoContent)
        assertEquals("true", allowed.headers[HttpHeaders.AccessControlAllowCredentials])
        assertEquals("content-type,x-foo", allowed.headers[HttpHeaders.AccessControlAllowHeaders])
        assertEquals("POST", allowed.headers[HttpHeaders.AccessControlAllowMethods])
        assertEquals("http://localhost:3000", allowed.headers[HttpHeaders.AccessControlAllowOrigin])

        val refused = client.options("/Booking") {
            header(HttpHeaders.Origin, "http://evil.example")
            header(HttpHeaders.AccessControlRequestMethod, "POST")
        }

        refused.assertStatus(HttpStatusCode.NoContent)
        assertNull(refused.headers[HttpHeaders.AccessControlAllowOrigin])
        assertNotNull(refused.headers["X-Fbs-Trace-Id"])
    }

    private suspend fun json(acceptEncoding: String?): HttpResponse =
        client.get("/openapi/v1.json") { if (acceptEncoding != null) header(HttpHeaders.AcceptEncoding, acceptEncoding) }

    @Test
    fun `Json is compressed with brotli or gzip as the client prefers and brotli when it has no preference`() = runBlocking {
        val plain = json(null).bodyAsText()

        val none = json(null)
        assertNull(none.headers[HttpHeaders.ContentEncoding])
        assertEquals("Accept-Encoding", none.headers[HttpHeaders.Vary])

        for ((accept, encoding) in listOf(
            "gzip, deflate, br" to "br", "br, gzip" to "br", "gzip;q=0.5, br" to "br", "*" to "br", "BR" to "br", "br;q=0, gzip" to "gzip", "gzip, br;q=0.9" to "gzip",
            "deflate" to null, "identity" to null,
        )) {
            val response = json(accept)
            assertEquals(encoding, response.headers[HttpHeaders.ContentEncoding], "Accept-Encoding: $accept")
        }

        Brotli4jLoader.ensureAvailability()
        assertEquals(plain, String(Decoder.decompress(json("br").bodyAsBytes()).decompressedData, Charsets.UTF_8))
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
    fun `The API reference page is where Scalar had it`() = runBlocking {
        val redirect = client.get("/scalar")
        redirect.assertStatus(HttpStatusCode.Found)
        assertEquals("scalar/", redirect.headers[HttpHeaders.Location])

        val page = client.get("/scalar/")
        page.assertStatus(HttpStatusCode.OK)
        assertEquals("text/html", page.headers[HttpHeaders.ContentType])
        val html = page.bodyAsText()
        assertContains(html, "<title>Scalar API Reference</title>")
        assertContains(html, "'%2Fscalar%2F',")
        assertContains(html, """{"favicon":"favicon.svg","_integration":"dotnet","sources":[{"title":"v1","url":"openapi/v1.json"}]}""")
        assertContains(client.get("/scalar/v1").bodyAsText(), "'%2Fscalar%2Fv1',")

        val script = client.get("/scalar/scalar.js") { header(HttpHeaders.AcceptEncoding, "gzip") }
        script.assertStatus(HttpStatusCode.OK)
        assertEquals("text/javascript", script.headers[HttpHeaders.ContentType])
        assertEquals("gzip", script.headers[HttpHeaders.ContentEncoding])
        assertEquals("no-cache", script.headers[HttpHeaders.CacheControl])
        val etag = assertNotNull(script.headers[HttpHeaders.ETag])
        assertContains(String(GZIPInputStream(ByteArrayInputStream(script.bodyAsBytes())).readBytes(), Charsets.UTF_8), "scalar")
        assertContains(client.get("/scalar/scalar.js").bodyAsText(), "scalar")
        client.get("/scalar/scalar.js") { header(HttpHeaders.IfNoneMatch, etag) }.assertStatus(HttpStatusCode.NotModified)
        client.get("/scalar/scalar.aspnetcore.js").assertStatus(HttpStatusCode.OK)
        assertEquals("image/svg+xml", client.get("/scalar/favicon.svg").headers[HttpHeaders.ContentType])
    }
}
