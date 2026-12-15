package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.endpoints.auth.OtpAttemptTracker
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance

/** Signing in with a code that is sent on Telegram. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthTests {
    private val factory = DatabaseFbsApiFactory()

    private lateinit var client: HttpClient

    @AfterAll
    fun close() = factory.close()

    @BeforeEach
    fun createClient() {
        client = factory.createClient()
    }

    private suspend fun requestCode(phone: String): String {
        val sent = factory.telegram.messages.size
        client.postJson("/Auth/Login", """{"phone":"$phone"}""").assertStatus(HttpStatusCode.NoContent)

        val message = factory.telegram.waitForMessages(sent + 1)[sent]
        return Regex("""\d{6}""").find(message.text)!!.value
    }

    private suspend fun verify(phone: String, code: String): HttpResponse = client.postJson("/Auth/Verify", """{"phone":"$phone","code":"$code"}""")

    /** Six digit codes that aren't the real one. */
    private fun wrongCodes(code: String, count: Int): List<String> = (0..count).map { "${it}00000" }.filter { it != code }.take(count)

    @Test
    fun `Signs in with the code sent on telegram`() = runBlocking {
        val code = requestCode(Users.BOOKER)

        val response = verify(Users.BOOKER, code)

        assertTrue(response.status.value in 200..299, "Expected success but found ${response.status}")
        assertTrue(response.headers.getAll(HttpHeaders.SetCookie).orEmpty().any { it.startsWith(".AspNetCore.Cookies=") })
        // The code can't be used again
        assertEquals(0, factory.storedCodeCount())
    }

    @Test
    fun `A wrong code is rejected`() = runBlocking {
        val code = requestCode(Users.BOOKER)
        val wrong = if (code == "000000") "111111" else "000000"

        val response = verify(Users.BOOKER, wrong)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(1, factory.storedCodeCount())
    }

    @Test
    fun `A code works just before it expires`() = runBlocking {
        val code = requestCode(Users.BOOKER)
        factory.ageCode(Users.BOOKER, Duration.ofMinutes(4))

        val response = verify(Users.BOOKER, code)

        assertTrue(response.status.value in 200..299, "Expected success but found ${response.status}")
    }

    @Test
    fun `A code expires after five minutes`() = runBlocking {
        val code = requestCode(Users.BOOKER)
        factory.ageCode(Users.BOOKER, Duration.ofMinutes(6))

        val response = verify(Users.BOOKER, code)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertFalse(response.headers.contains(HttpHeaders.SetCookie))
    }

    @Test
    fun `A code can only be tried five times`() = runBlocking {
        val code = requestCode(Users.BOOKER)

        for (wrong in wrongCodes(code, OtpAttemptTracker.MAX_ATTEMPTS)) {
            assertEquals(HttpStatusCode.Unauthorized, verify(Users.BOOKER, wrong).status)
        }

        // Even the right code is refused now, so guessing can't get through by persistence
        val response = verify(Users.BOOKER, code)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertFalse(response.headers.contains(HttpHeaders.SetCookie))
    }

    @Test
    fun `Fewer wrong guesses do not use up the code`() = runBlocking {
        val code = requestCode(Users.BOOKER)

        for (wrong in wrongCodes(code, OtpAttemptTracker.MAX_ATTEMPTS - 1)) {
            assertEquals(HttpStatusCode.Unauthorized, verify(Users.BOOKER, wrong).status)
        }

        val response = verify(Users.BOOKER, code)

        assertTrue(response.status.value in 200..299, "Expected success but found ${response.status}")
    }

    @Test
    fun `A new code gets a fresh set of attempts`() = runBlocking {
        val code = requestCode(Users.BOOKER)
        for (wrong in wrongCodes(code, OtpAttemptTracker.MAX_ATTEMPTS)) {
            verify(Users.BOOKER, wrong)
        }

        // A new code can only be asked for a minute after the last one
        factory.ageCode(Users.BOOKER, Duration.ofMinutes(2))
        val newCode = requestCode(Users.BOOKER)

        val response = verify(Users.BOOKER, newCode)

        assertTrue(response.status.value in 200..299, "Expected success but found ${response.status}")
    }

    // A login code belongs to a phone number, not to a tenant, and every test asks for one for the same
    // number, so one left by the last test would stop the next asking for another
    @BeforeEach
    fun clearLoginCodes() = runBlocking { factory.clearLoginCodes() }
}
