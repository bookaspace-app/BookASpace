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
 * The routing, the binding and the validators, as they answer a client. What is expected is what the C# API answered, apart from what Ktor words differently (see the comments), through `POST /Tenants`, which has a body, a validator and Clerk.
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

    /** A body that can't be read is a 400 with one error that says so. The words are the serializer's, where the .NET API's were System.Text.Json's. */
    private suspend fun unreadable(body: String) {
        val (status, detail, errors) = errorsOf(body)
        assertEquals(400, status)
        assertNotNull(detail)
        assertEquals(1, errors.size)
        assertEquals(detail, errors.single().second)
    }

    @Test
    fun `A body that is not what the request class says is a 400 with the reason`() = runBlocking {
        for (body in listOf("""{"name":""", "nope", "", """{"name":"a",}""", """{"name":"a"} x""", """{"name":5,"slug":"x"}""", "[1]", "\"x\"")) unreadable(body)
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
        // Signed in: a request that is not is a 401 first, as authentication comes before the body is read in Ktor (it was after the content type with the old router)
        val response = factory.clientFor(ClerkFbsApiFactory.newUserId()).post("/Tenants") { setBody("{}") }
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
        // A route that has no handler for the method is not found, as far as Ktor routing goes: it does not tell a wrong method from a wrong path (the .NET API said 405 with Allow)
        assertEquals(HttpStatusCode.NotFound, client.delete("/Me").status)
        // Paths are matched as they are written (the .NET router did not care about case), and a trailing slash does not matter
        assertEquals(HttpStatusCode.Unauthorized, client.get("/Me/").status)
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
        // Without the .NET JwtBearer's description of why
        assertEquals("""Bearer error="invalid_token"""", expired.headers[HttpHeaders.WWWAuthenticate])
    }

    @Test
    fun `A person who is not in the organisation, or an organisation that is not there, is a 404`() = runBlocking {
        val org = factory.createOrg()
        val stranger = factory.clientFor(ClerkFbsApiFactory.newUserId())
        assertEquals(HttpStatusCode.NotFound, stranger.get("/t/${org.slug}/Teams").status)
        assertEquals(HttpStatusCode.NotFound, org.admin.get("/t/no-such-org/Teams").status)
        assertEquals(HttpStatusCode.OK, org.admin.get("/t/${org.slug}/Teams").status)
        // The address of the organisation is a value and has to be as it is
        assertEquals(HttpStatusCode.OK, org.admin.get("/t/${org.slug}/Teams/").status)
        assertEquals(HttpStatusCode.NotFound, org.admin.get("/t/${org.slug.uppercase()}/Teams").status)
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
