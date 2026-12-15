package app.bookaspace.fbs.platform

import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.FbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.assertStoredBookings
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** The API while the data is being moved: everything can be read, and nothing can be changed. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MaintenanceTests {
    private val factory = DatabaseFbsApiFactory().also { it.useSetting("Maintenance:ReadOnly", "true") }

    @AfterAll
    fun close() = factory.close()

    private fun success(response: HttpResponse) = assertTrue(response.status.value in 200..299, "Expected success but found ${response.status}")

    @Test
    fun `Things can still be read`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)

        success(client.get("/Booking"))
        success(client.get("/Facility"))
        success(client.get("/health"))
    }

    @Test
    fun `Nothing can be changed and it says to try again`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)
        val day = OffsetDateTime.now(ZoneOffset.UTC).plusDays(3).truncatedTo(ChronoUnit.DAYS)

        val made = client.postJson(
            "/Booking",
            """{"conduct":"Range","facilityName":"Field","startDateTime":"${day.plusHours(8)}","endDateTime":"${day.plusHours(10)}"}""",
        )
        val cancelled = client.deleteIt("/Booking/${UUID.randomUUID()}")
        val login = client.postJson("/Auth/Login", """{"phone":"${Users.BOOKER}"}""")

        for (response in listOf(made, cancelled, login)) {
            response.assertStatus(HttpStatusCode.ServiceUnavailable)
            assertNotNull(response.headers[HttpHeaders.RetryAfter])
            assertEquals("application/problem+json", response.contentType()!!.withoutParameters().toString())
        }

        // Nothing was made, and Telegram was not told
        factory.assertStoredBookings(0)
        delay(200)
        assertTrue(factory.telegram.messages.isEmpty())
    }

    @Test
    fun `A telegram update is refused so that telegram sends it again later`() = runBlocking {
        val client = factory.createClient()

        val response = client.post("/Bot") {
            header("X-Telegram-Bot-Api-Secret-Token", FbsApiFactory.TELEGRAM_WEBHOOK_SECRET)
            contentType(ContentType.Application.Json)
            setBody("""{"update_id":1}""")
        }

        response.assertStatus(HttpStatusCode.ServiceUnavailable)
    }

    @Test
    fun `Without the setting nothing is refused`() = runBlocking {
        DatabaseFbsApiFactory().use { normal ->
            val client = normal.createClientFor(Users.BOOKER)

            val response = client.deleteIt("/Booking/${UUID.randomUUID()}")

            response.assertStatus(HttpStatusCode.NotFound)
        }
    }
}
