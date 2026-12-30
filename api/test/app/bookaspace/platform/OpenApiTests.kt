package app.bookaspace.platform

import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * The OpenAPI document is generated from the routes, and the web app's client is generated from it. So it has to have what that client needs, which is partly said
 * by hand on the routes (`Describe.kt`) and is easy to forget on a new one: a name and an answer for each operation, and types that can be told apart.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenApiTests {
    private val factory = ClerkApiFactory()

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
    }

    /** What Telegram and Clerk call, which is not for the web app: hidden with `hide()`. */
    private val notDescribed = setOf("post /bot", "post /webhooks/clerk")

    /** The method and path of every route under [route], for the ones that are for a method: `GET /t/{slug}/teams`. */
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

    /** What the API has that is its own: the routes of the Ktor application, but not the health checks, the document and the page. */
    private fun registered(): Set<String> =
        ktorRoutes(factory.app.application.routing {}).filterNot { it.contains("{...}") }.map { it.lowercase() }.filterNot { entry ->
            val path = entry.substringAfter(' ')
            path == "/health" || path == "/alive" || path.startsWith("/openapi/") || path == "/scalar" || path.startsWith("/scalar/")
        }.toSet()

    @Test
    fun `The document lists every route that is registered and only those`() = runBlocking {
        val document = Json.parseToJsonElement(factory.createClient().get("/openapi/v1.json").bodyAsText()).jsonObject
        val described =
            document.getValue("paths").jsonObject.flatMap { (path, item) -> item.jsonObject.keys.map { method -> "${method.uppercase()} $path".lowercase() } }.toSet()
        val routes = registered()

        val missingFromDocument = (routes - described - notDescribed).sorted()
        val missingFromRoutes = (described - routes).sorted()

        assertTrue(
            missingFromDocument.isEmpty() && missingFromRoutes.isEmpty(),
            "Registered but not in /openapi/v1.json: $missingFromDocument. In /openapi/v1.json but not registered: $missingFromRoutes.",
        )
    }

    private suspend fun document(): JsonObject = Json.parseToJsonElement(factory.createClient().get("/openapi/v1.json").bodyAsText()).jsonObject

    /** Every operation by its method and path: `get /t/{slug}/teams`. */
    private fun operations(document: JsonObject): Map<String, JsonObject> =
        document.getValue("paths").jsonObject.flatMap { (path, item) -> item.jsonObject.map { (method, operation) -> "$method $path" to operation.jsonObject } }.toMap()

    @Test
    fun `Every operation has a name of its own`() = runBlocking {
        val ids = operations(document()).mapValues { (_, operation) -> operation["operationId"]?.jsonPrimitive?.content }

        assertEquals(emptySet(), ids.filterValues { it == null }.keys)
        assertEquals(emptyMap(), ids.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 })
        // The web app's hooks are named after these, whether the name is from the address or said on the route
        assertEquals("OrgTeamsByIdPutEndpoint", ids["put /t/{slug}/teams/{id}"])
        assertEquals("OrgGetEndpoint", ids["get /t/{slug}"])
        assertEquals("FacilityTimeSlotsGetEndpoint", ids["get /facility/{name}/time-slots"])
    }

    @Test
    fun `Every operation says what it answers when it works`() = runBlocking {
        val without = operations(document()).filterValues { operation ->
            val (status, response) = operation.getValue("responses").jsonObject.entries.singleOrNull { it.key.startsWith("2") } ?: return@filterValues true
            val schema = response.jsonObject["content"]?.jsonObject?.get("application/json")?.jsonObject?.get("schema")
            // No body is only right for a 204
            (status == "204") != (schema == null)
        }

        assertEquals(emptySet(), without.keys, "Say what they answer with responds or respondsNoContent.")
    }

    @Test
    fun `Schemas have short names and the formats of what is text in JSON`() = runBlocking {
        val document = document()
        val schemas = document.getValue("components").jsonObject.getValue("schemas").jsonObject

        // Two classes with the same name get the whole name of the class, or a number: give them a JsonSchema.Title
        assertEquals(emptyList(), schemas.keys.filter { '.' in it || it.last().isDigit() })

        fun format(schema: String, property: String) = schemas.getValue(schema).jsonObject.getValue("properties").jsonObject.getValue(property).jsonObject["format"]?.jsonPrimitive?.content
        assertEquals("uuid", format("OrgBookingsBookingResponse", "id"))
        assertEquals("date-time", format("OrgBookingsBookingResponse", "startDateTime"))
        assertEquals("date-time", format("OrgAuditGetResponse", "at"))

        val parameters = operations(document).getValue("get /t/{slug}/bookings").getValue("parameters").jsonArray.associate {
            it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("schema").jsonObject
        }
        assertEquals("date-time", parameters.getValue("from")["format"]?.jsonPrimitive?.content)
        assertEquals("boolean", parameters.getValue("mine")["type"]?.jsonPrimitive?.content)
    }
}
