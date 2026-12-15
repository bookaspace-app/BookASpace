package app.bookaspace.fbs.app

import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * The router, the binder and the validators, as they answer a client. What is expected is what the C# API answered (compared byte for byte, apart from
 * the trace ID), through `POST /Tenants`, which has a body, a validator and Clerk.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HttpFrameworkTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun post(body: String, contentType: String = "application/json") =
        factory.clientFor(ClerkFbsApiFactory.newUserId()).post("/Tenants") {
            header(HttpHeaders.ContentType, contentType)
            setBody(body)
        }

    private suspend fun errorsOf(body: String): Triple<Int, String?, List<Triple<String, String, String?>>> {
        val response = post(body)
        assertEquals("application/problem+json; charset=utf-8", response.headers[HttpHeaders.ContentType])
        val json = response.json().jsonObject
        assertNotNull(json["traceId"])
        assertEquals(listOf("type", "title", "status", "instance", "traceId"), json.keys.take(5))
        return Triple(
            json.getValue("status").jsonPrimitive.content.toInt(),
            json["detail"]?.jsonPrimitive?.content,
            json.getValue("errors").jsonArray.map {
                val e = it.jsonObject
                Triple(e.getValue("name").jsonPrimitive.content, e.getValue("reason").jsonPrimitive.content, e["code"]?.jsonPrimitive?.content)
            },
        )
    }

    private suspend fun syntax(body: String, reason: String, name: String = "serializerErrors") {
        val (status, detail, errors) = errorsOf(body)
        assertEquals(400, status)
        assertEquals(reason, detail)
        assertEquals(listOf(Triple(name, reason, null)), errors)
    }

    @Test
    fun `Malformed JSON is answered with System Text Json's words and positions`() = runBlocking {
        syntax(
            """{"name":""",
            "Expected depth to be zero at the end of the JSON payload. There is an open JSON object or array that should be closed. LineNumber: 0 | BytePositionInLine: 8.",
            name = "name",
        )
        syntax("nope", "'nope' is an invalid JSON literal. Expected the literal 'null'. LineNumber: 0 | BytePositionInLine: 1.")
        syntax("", "The input does not contain any JSON tokens. Expected the input to start with a valid JSON token, when isFinalBlock is true. LineNumber: 0 | BytePositionInLine: 0.")
        syntax("""{"name":"a",}""", "The JSON object contains a trailing comma at the end which is not supported in this mode. Change the reader options. LineNumber: 0 | BytePositionInLine: 12.")
        syntax("""{"name":"a"} x""", "'x' is invalid after a single JSON value. Expected end of data. LineNumber: 0 | BytePositionInLine: 13.")
    }

    @Test
    fun `A value of the wrong type is told by the name of the property`() = runBlocking {
        val (status, detail, errors) = errorsOf("""{"name":5,"slug":"x"}""")
        assertEquals(400, status)
        assertEquals("Cannot get the value of a token type 'Number' as a string.", detail)
        assertEquals(listOf(Triple("name", "Cannot get the value of a token type 'Number' as a string.", null)), errors)
        syntax("[1]", "The JSON value could not be converted to Fbs.WebApi.Endpoints.Tenants.Post.Request. Path: $ | LineNumber: 0 | BytePositionInLine: 1.")
        syntax("\"x\"", "The JSON value could not be converted to Fbs.WebApi.Endpoints.Tenants.Post.Request. Path: $ | LineNumber: 0 | BytePositionInLine: 3.")
    }

    @Test
    fun `Validation failures name every property, with the code of the rule, and have no detail when there are several`() = runBlocking {
        val (status, detail, errors) = errorsOf("""{"name":"","slug":"A b","timeZone":"Nope"}""")
        assertEquals(400, status)
        assertEquals(null, detail)
        assertEquals(listOf("name", "slug", "timeZone"), errors.map { it.first })
        assertEquals("The name has to be between 2 and 100 characters.", errors[0].second)
        assertEquals("PredicateValidator", errors[0].third)
    }

    @Test
    fun `A body that is not JSON is refused as an unsupported media type before anything else`() = runBlocking {
        val response = factory.createClient().post("/Tenants") { setBody("{}") }
        assertEquals(HttpStatusCode.UnsupportedMediaType, response.status)
        val text = factory.clientFor(ClerkFbsApiFactory.newUserId()).post("/Tenants") {
            contentType(ContentType.Text.Plain)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, text.status)
    }

    @Test
    fun `What is not there is a bare 404 and a wrong method is a 405 that says what is allowed`() = runBlocking {
        val client = factory.createClient()
        val missing = client.get("/nothing/here")
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals("", missing.bodyAsText())
        val wrong = client.delete("/Me")
        assertEquals(HttpStatusCode.MethodNotAllowed, wrong.status)
        assertEquals("GET", wrong.headers[HttpHeaders.Allow])
        // Paths do not care about case or a trailing slash
        assertEquals(HttpStatusCode.Unauthorized, client.get("/me/").status)
    }

    @Test
    fun `A Clerk endpoint tells without a token only that a token is wanted`() = runBlocking {
        val none = factory.createClient().get("/Me")
        assertEquals(HttpStatusCode.Unauthorized, none.status)
        assertEquals("Bearer", none.headers[HttpHeaders.WWWAuthenticate])
        assertEquals("", none.bodyAsText())
        val junk = factory.createClient().get("/Me") { header(HttpHeaders.Authorization, "Bearer not.a.token") }
        assertEquals("""Bearer error="invalid_token"""", junk.headers[HttpHeaders.WWWAuthenticate])
        val expired = factory.createClient().get("/Me") {
            header(HttpHeaders.Authorization, "Bearer " + factory.clerk.token("user_x", validFor = java.time.Duration.ofMinutes(-5)))
        }
        assertTrue(expired.headers[HttpHeaders.WWWAuthenticate]!!.startsWith("""Bearer error="invalid_token", error_description="The token expired at '"""))
    }

    @Test
    fun `A person who is not in the organisation, or an organisation that is not there, is a 404`() = runBlocking {
        val org = factory.createOrg()
        val stranger = factory.clientFor(ClerkFbsApiFactory.newUserId())
        assertEquals(HttpStatusCode.NotFound, stranger.get("/t/${org.slug}/Units").status)
        assertEquals(HttpStatusCode.NotFound, org.admin.get("/t/no-such-org/Units").status)
        assertEquals(HttpStatusCode.OK, org.admin.get("/t/${org.slug}/Units").status)
        // The words of the path match in any case, but the address of the organisation is a value and has to be as it is
        assertEquals(HttpStatusCode.OK, org.admin.get("/T/${org.slug}/units/").status)
        assertEquals(HttpStatusCode.NotFound, org.admin.get("/t/${org.slug.uppercase()}/Units").status)
    }

    @Test
    fun `An organisation is made with its founder as admin and the address cannot be used twice or be reserved`() = runBlocking {
        val org = factory.createOrg(orgName = "Made Here")
        val me = org.admin.get("/Me").json().jsonObject
        val membership = me.getValue("memberships").jsonArray.single().jsonObject
        assertEquals(org.slug, membership.getValue("tenantSlug").jsonPrimitive.content)
        assertEquals("Admin", membership.getValue("role").jsonPrimitive.content)

        val again = factory.clientFor(ClerkFbsApiFactory.newUserId()).postJson("/Tenants", """{"name":"Again","slug":"${org.slug}"}""")
        assertEquals(HttpStatusCode.Conflict, again.status)
        val problem = again.json().jsonObject
        assertEquals("Conflict", problem.getValue("title").jsonPrimitive.content)
        assertEquals("slug-taken", problem.getValue("errors").jsonArray.single().jsonObject.getValue("code").jsonPrimitive.content)
        assertEquals("That address is taken.", problem.getValue("detail").jsonPrimitive.content)
    }
}
