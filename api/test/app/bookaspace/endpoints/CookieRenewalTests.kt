package app.bookaspace.endpoints

import app.bookaspace.testing.CookieApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.postJson
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The cookie of the phone number sign-in lasts a day from when it was last used, not from when it was made: used in its second half, it is given a new day. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CookieRenewalTests {
    private class SteppingClock : Clock() {
        @Volatile
        var now: Instant = Instant.now()

        override fun instant(): Instant = now

        override fun getZone(): ZoneId = ZoneId.of("UTC")

        override fun withZone(zone: ZoneId): Clock = this
    }

    private val clock = SteppingClock()
    private val factory = CookieApiFactory(clock)

    @AfterAll
    fun close() = factory.close()

    private suspend fun signIn(): String {
        val client = factory.createPlainClient()
        factory.clearLoginCodes()
        val sent = factory.telegram.messages.size
        client.postJson("/auth/login", """{"phone":"${Users.BOOKER}"}""").assertStatus(HttpStatusCode.NoContent)
        val code = Regex("""\d{6}""").find(factory.telegram.waitForMessages(sent + 1)[sent].text)!!.value
        val verified = client.postJson("/auth/verify", """{"phone":"${Users.BOOKER}","code":"$code"}""")
        verified.assertStatus(HttpStatusCode.NoContent)
        return CookieApiFactory.cookieOf(verified)
    }

    private suspend fun meAfter(cookie: String, hours: Long): Pair<HttpStatusCode, String?> {
        clock.now = clock.now.plus(Duration.ofHours(hours))
        val response = factory.createPlainClient().get("/auth/me") { header(HttpHeaders.Cookie, cookie) }
        return response.status to response.headers.getAll(HttpHeaders.SetCookie)?.singleOrNull()
    }

    @Test
    fun `A cookie used in its second half is given a new day, and one used in its first half is left`() = runBlocking {
        val cookie = signIn()

        val (early, earlySet) = meAfter(cookie, 6)
        assertEquals(HttpStatusCode.OK, early)
        assertNull(earlySet)

        val (late, lateSet) = meAfter(cookie, 7)
        assertEquals(HttpStatusCode.OK, late)
        val renewed = lateSet!!.substringBefore(";")

        // 13 hours after signing in, and another 13 later, which is past the first day but not the renewed one
        val (later, _) = meAfter(renewed, 13)
        assertEquals(HttpStatusCode.OK, later)
    }

    @Test
    fun `A cookie that is a day old is refused`() = runBlocking {
        val cookie = signIn()

        val (status, set) = meAfter(cookie, 25)

        assertEquals(HttpStatusCode.Unauthorized, status)
        assertNull(set)
    }
}
