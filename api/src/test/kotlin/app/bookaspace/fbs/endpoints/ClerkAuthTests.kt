package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.ClerkTestIssuer
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.FbsApiFactory
import app.bookaspace.fbs.testing.SigningKey
import app.bookaspace.fbs.testing.json
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Signing in with a session token from Clerk, which is checked against Clerk's keys. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClerkAuthTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private suspend fun status(token: String?, path: String = "/Me") =
        factory.createClient().get(path) { if (token != null) header(HttpHeaders.Authorization, "Bearer $token") }.status

    @Test
    fun `A session token from Clerk signs in and makes an account from what it says`() = runBlocking {
        val response = factory.clientFor("user_first_${System.nanoTime()}", "First Person").get("/Me")

        assertEquals(HttpStatusCode.OK, response.status)
        val me = response.json().jsonObject
        assertEquals("First Person", me.getValue("name").jsonPrimitive.content)
        assertTrue(me.getValue("memberships").toString() == "[]")
    }

    @Test
    fun `Without a token or with one that is not a token it is unauthorized`() = runBlocking {
        val none = factory.createClient().get("/Me")
        assertEquals(HttpStatusCode.Unauthorized, none.status)
        assertEquals("Bearer", none.headers[HttpHeaders.WWWAuthenticate])
        val junk = factory.createClient().get("/Me") { header(HttpHeaders.Authorization, "Bearer not.a.token") }
        assertEquals(HttpStatusCode.Unauthorized, junk.status)
        assertTrue(junk.headers[HttpHeaders.WWWAuthenticate]!!.startsWith("Bearer error=\"invalid_token\""))
    }

    @Test
    fun `Tokens that expired, were forged, are from another issuer or app, or use another algorithm are unauthorized`() = runBlocking {
        val clerk = factory.clerk
        assertEquals(HttpStatusCode.Unauthorized, status(clerk.token("user_late", validFor = Duration.ofMinutes(-5))))
        assertEquals(HttpStatusCode.Unauthorized, status(clerk.token("user_forged", signWith = ClerkTestIssuer.anotherKey())))
        assertEquals(HttpStatusCode.Unauthorized, status(clerk.token("user_elsewhere", issuer = "https://someone-else.example")))
        assertEquals(HttpStatusCode.Unauthorized, status(clerk.token("user_other_app", authorizedParty = "https://another-app.example")))
        assertEquals(HttpStatusCode.Unauthorized, status(clerk.token("user_no_app", authorizedParty = null)))
        assertEquals(
            HttpStatusCode.Unauthorized,
            status(clerk.token("user_hs", signWith = SigningKey.Secret(ByteArray(64)), algorithm = "HS256")),
        )
        assertEquals(HttpStatusCode.Unauthorized, status(clerk.token("user_none", algorithm = "none")))
    }

    @Test
    fun `Without Clerk turned on there is nothing for it`() = runBlocking {
        DatabaseFbsApiFactory().use { plain ->
            assertEquals(HttpStatusCode.NotFound, plain.createClient().get("/Me").status)
        }
    }

    @Test
    fun `Clerk without the database refuses to start and says why`() {
        object : FbsApiFactory() {
            override fun configure() {
                super.configure()
                useSetting("Clerk:Issuer", ClerkTestIssuer.ISSUER)
                useSetting("Clerk:AuthorizedParties:0", ClerkTestIssuer.APP)
            }
        }.use { f ->
            val e = assertFailsWith<Exception> { f.createClient() }
            assertTrue(e.toString().contains("ConnectionStrings:db"), e.toString())
        }
    }

    @Test
    fun `Clerk without authorized parties refuses to start and says why`() {
        object : DatabaseFbsApiFactory() {
            override fun configure() {
                super.configure()
                useSetting("Clerk:Issuer", ClerkTestIssuer.ISSUER)
            }
        }.use { f ->
            val e = assertFailsWith<Exception> { f.createClient() }
            assertTrue(e.toString().contains("Clerk:AuthorizedParties"), e.toString())
        }
    }
}
