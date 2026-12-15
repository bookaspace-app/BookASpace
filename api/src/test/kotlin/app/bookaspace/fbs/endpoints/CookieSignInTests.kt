package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.testing.CookieFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance

/**
 * The cookie end to end, with the real cookie scheme and not the header the other tests sign in with: sign in by code, use the cookie, sign out; and what a
 * request without one is told, which is what the reference API (`reference-responses.txt`) sends: `401`, nothing in the body, and a `Location` that
 * is ASP.NET's redirect to a login page that is never followed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CookieSignInTests {
    private val factory = CookieFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    @BeforeEach
    fun clearLoginCodes() = runBlocking { factory.clearLoginCodes() }

    private suspend fun signIn(phone: String): String {
        val client = factory.createPlainClient()
        val sent = factory.telegram.messages.size
        client.postJson("/Auth/Login", """{"phone":"$phone"}""").assertStatus(HttpStatusCode.NoContent)
        val code = Regex("""\d{6}""").find(factory.telegram.waitForMessages(sent + 1)[sent].text)!!.value
        val verified = client.postJson("/Auth/Verify", """{"phone":"$phone","code":"$code"}""")
        verified.assertStatus(HttpStatusCode.NoContent)
        return CookieFbsApiFactory.cookieOf(verified)
    }

    @Test
    fun `The cookie that signing in sets is what the other endpoints know the user by`() = runBlocking {
        val cookie = signIn(Users.BOOKER)
        val client = factory.createPlainClient()

        val me = client.get("/Auth/Me") { header(HttpHeaders.Cookie, cookie) }

        me.assertStatus(HttpStatusCode.OK)
        val user = me.json().jsonObject
        assertEquals(Users.BOOKER, user.getValue("phone").jsonPrimitive.content)
        assertEquals("CPT Booker", user.getValue("name").jsonPrimitive.content)
        assertEquals("Alpha", user.getValue("unit").jsonPrimitive.content)
        client.get("/Facility") { header(HttpHeaders.Cookie, cookie) }.assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `The cookie is encrypted, httponly, lax and lasts a day`() = runBlocking {
        val client = factory.createPlainClient()
        factory.clearLoginCodes()
        val sent = factory.telegram.messages.size
        client.postJson("/Auth/Login", """{"phone":"${Users.BOOKER}"}""")
        val code = Regex("""\d{6}""").find(factory.telegram.waitForMessages(sent + 1)[sent].text)!!.value

        val response = client.postJson("/Auth/Verify", """{"phone":"${Users.BOOKER}","code":"$code"}""")

        val setCookie = response.headers.getAll(HttpHeaders.SetCookie)!!.single()
        assertTrue(setCookie.startsWith(".AspNetCore.Cookies="), setCookie)
        assertTrue(setCookie.contains("; path=/"), setCookie)
        assertTrue(setCookie.contains("; samesite=lax"), setCookie)
        assertTrue(setCookie.endsWith("; httponly"), setCookie)
        assertTrue(setCookie.contains("max-age=86399"), setCookie)
        assertTrue(!setCookie.contains(Users.BOOKER), "The phone number is in the cookie in the clear")
        assertEquals("no-cache,no-store", response.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `Without a cookie, or with one that is not ours, a cookie endpoint is a 401 with a Location and no body`() = runBlocking {
        val client = factory.createPlainClient()

        for (cookie in listOf(null, ".AspNetCore.Cookies=not-a-cookie")) {
            val response = client.get("/Auth/Me") { if (cookie != null) header(HttpHeaders.Cookie, cookie) }

            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals("", response.bodyAsText())
            assertEquals("${factory.app.baseUrl}/Account/Login?ReturnUrl=%2FAuth%2FMe", response.headers[HttpHeaders.Location])
        }
    }

    @Test
    fun `The endpoints that look at the cookie themselves are not refused before they are reached`() = runBlocking {
        val client = factory.createPlainClient()

        // AllowAnonymous: it is the endpoint that says "User does not exist", which is a 500
        assertEquals(HttpStatusCode.InternalServerError, client.get("/Admin/Users").status)
        // And signing in and out need no cookie
        assertEquals(HttpStatusCode.Unauthorized, client.postJson("/Auth/Verify", "{}").status)
    }

    @Test
    fun `Signing out expires the cookie`() = runBlocking {
        val cookie = signIn(Users.BOOKER)
        val client = factory.createPlainClient()

        val response = client.post("/Auth/Logout") { header(HttpHeaders.Cookie, cookie) }

        response.assertStatus(HttpStatusCode.NoContent)
        assertEquals(
            ".AspNetCore.Cookies=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/; samesite=lax; httponly",
            response.headers.getAll(HttpHeaders.SetCookie)!!.single(),
        )
    }
}
