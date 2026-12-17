package app.bookaspace.fbs.platform

import app.bookaspace.fbs.http.Routes
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.PathSegmentTailcardRouteSelector
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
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
 * the API does: every route that is registered (in the Ktor application, and in the old router until the last of it is converted) is in it, and everything in it is a route.

 * The test looks at which methods and paths there are, not at the shapes of what is sent and received: those are for whoever edits the document.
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

    /** The method and path of every route under [route], for the ones that are for a method: `GET /t/{slug}/Teams`. */
    private fun ktorRoutes(route: Route, path: String = ""): List<String> {
        val selector = route.selector
        val here =
            when (selector) {
                is PathSegmentConstantRouteSelector -> "$path/${selector.value}"
                is PathSegmentParameterRouteSelector -> "$path/{${selector.name}}"
                is PathSegmentTailcardRouteSelector -> "$path/{...}"
                else -> path
            }
        val own = if (selector is HttpMethodRouteSelector) listOf("${selector.method.value} $here") else emptyList()
        return own + route.children.flatMap { ktorRoutes(it, here) }
    }

    /** What the API has that is its own: the routes of the Ktor application and those that the old router still serves, but not the health checks, the document and the page. */
    private fun registered(): Set<String> {
        val core = factory.app.core
        val legacy = Routes(core)
        core.slices.all.forEach { it.routes(legacy) }
        val native = ktorRoutes(factory.app.application.routing {}).filterNot { it.contains("{...}") }
        // The document writes `/Booking/{id}` where the old router has `/Booking/{id:guid}`
        return (native + legacy.all.map { "${it.method} ${it.pattern.replace(routeConstraint, "{$1}")}" }).map { it.lowercase() }.filterNot { entry ->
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
