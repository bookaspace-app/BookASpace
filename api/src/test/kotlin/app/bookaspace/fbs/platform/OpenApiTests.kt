package app.bookaspace.fbs.platform

import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * The OpenAPI document is served from a resource, as nothing generates it any more. It is what the web app's client is generated from, so it has to say what
 * the API does: every route that is registered is in it, and everything in it is a route.
 *
 * Only after every slice is merged can this pass: until then the routes of the slices that are not there are reported as missing from the router.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenApiTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    @Test
    fun `The OpenAPI document is served`() = runBlocking {
        val client = factory.createClient()

        val response = client.get("/openapi/v1.json")

        response.assertStatus(HttpStatusCode.OK)
        assertEquals(ContentType.Application.Json, response.contentType()!!.withoutParameters())
        val document = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertTrue(document.getValue("openapi").toString().trim('"').startsWith("3."))
        assertTrue(document.getValue("paths").jsonObject.isNotEmpty())
        // As committed
        val committed = OpenApiTests::class.java.classLoader.getResourceAsStream("openapi/v1.json")!!.use { String(it.readBytes(), Charsets.UTF_8) }
        assertEquals(committed, response.bodyAsText())
    }

    /** `POST /Bot` is tagged Telegram, which the document leaves out, and the Clerk webhook is excluded from it. */
    private val notDescribed = setOf("post /bot", "post /webhooks/clerk")

    private val routeConstraint = Regex("""\{(\w+):[^}]+\}""")

    /** What the router has that is the API's: not the health checks, the document and the page that shows it. */
    private fun registered(): Set<String> {
        val core = factory.app.core
        val routes = Routes(core)
        core.slices.all.forEach { it.routes(routes) }
        // The document writes `/Booking/{id}` where the route is `/Booking/{id:guid}`
        return routes.all.map { "${it.method} ${it.pattern.replace(routeConstraint, "{$1}")}".lowercase() }.filterNot { entry ->
            val path = entry.substringAfter(' ')
            path == "/health" || path == "/alive" || path.startsWith("/openapi/") || path == "/scalar" || path.startsWith("/scalar/")
        }.toSet()
    }

    @Test
    fun `The document lists every route that is registered and only those`() = runBlocking {
        val document = Json.parseToJsonElement(factory.createClient().get("/openapi/v1.json").bodyAsText()).jsonObject
        val described =
            document.getValue("paths").jsonObject.flatMap { (path, item) -> item.jsonObject.keys.map { method -> "${method.uppercase()} $path".lowercase() } }.toSet()
        val routes = registered()

        val missingFromDocument = (routes - described - notDescribed).sorted()
        val missingFromRouter = (described - routes).sorted()

        assertTrue(
            missingFromDocument.isEmpty() && missingFromRouter.isEmpty(),
            "Registered but not in /openapi/v1.json: $missingFromDocument. In /openapi/v1.json but not registered: $missingFromRouter.",
        )
    }
}
