package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.testing.BookingTimes.json
import app.bookaspace.fbs.testing.BookingTimes.midnight
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import java.time.Duration
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Checks every operation stays under a second with years of bookings and realistic round trips to
 * Telegram.
 */
class PerformanceTests {
    private val factory = DatabaseFbsApiFactory()

    private val timings = mutableListOf<Pair<String, Duration>>()

    @BeforeEach
    fun addBookingsAndSubscribers() = runBlocking {
        val facilities = listOf("Eiger", "Field", "Gym")
        val users = listOf(Users.BOOKER, Users.SAME_UNIT, Users.ALL_GROUP, Users.OTHER_UNIT)
        factory.addBookings(
            (0 until EXISTING_BOOKINGS).map { i ->
                val start = midnight(-1 - i / 3).plusHours((8 + i % 3 * 3).toLong())
                Booking(
                    id = UUID.randomUUID(),
                    facilityName = facilities[i % facilities.size],
                    conduct = "Conduct $i",
                    description = "Past training",
                    pocName = "POC",
                    pocPhone = "6590000000",
                    startDateTime = start,
                    endDateTime = start.plusHours(2),
                    userPhone = users[i % users.size],
                )
            },
        )

        for (i in 0 until SUBSCRIBERS) {
            factory.addUser("Delta", "Subscriber $i", "6570000%03d".format(i), "${2000 + i}", "All")
        }

        factory.telegram.latency = Duration.ofMillis(100)
    }

    @AfterEach
    fun close() = factory.close()

    private suspend fun time(operation: String, send: suspend () -> HttpResponse): HttpResponse {
        val started = System.nanoTime()
        val response = send()
        response.bodyAsText()
        timings += operation to Duration.ofNanos(System.nanoTime() - started)
        if (response.status.value !in 200..299) fail("$operation failed with ${response.status}: ${response.bodyAsText()}")

        return response
    }

    @Test
    fun `Every operation takes under a second with thousands of bookings`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)

        time("List bookings (first request)") { client.get("/Booking") }
        val list = time("List bookings") { client.get("/Booking") }
        assertEquals(EXISTING_BOOKINGS, list.json().jsonArray.size)

        val created = time("Create booking") {
            client.postJson(
                "/Booking",
                """{"conduct":"Range","facilityName":"Field","startDateTime":"${json(midnight(10).plusHours(8))}","endDateTime":"${json(midnight(10).plusHours(10))}"}""",
            )
        }
        val id = created.json().jsonObject.getValue("id").jsonPrimitive.content

        time("List bookings after creating") { client.get("/Booking") }
        time("Get booking") { client.get("/Booking/$id") }
        time("Update booking") { client.postJson("/Booking/$id", """{"conduct":"Range practice"}""") }
        time("List bookings after updating") { client.get("/Booking") }
        time("Delete booking") { client.deleteIt("/Booking/$id") }
        time("List bookings after deleting") { client.get("/Booking") }

        time("Create batch of 8 bookings") {
            client.postJson(
                "/Booking/Batch",
                """{"conduct":"Field camp","slots":[${(20 until 28).joinToString(",") { day ->
                    """{"facilityName":"Eiger","startDateTime":"${json(midnight(day))}","endDateTime":"${json(midnight(day + 1))}"}"""
                }}]}""",
            )
        }
        val afterBatch = time("List bookings after batch") { client.get("/Booking") }
        assertEquals(EXISTING_BOOKINGS + 8, afterBatch.json().jsonArray.size)

        time("List facilities") { client.get("/Facility") }
        time("Get signed in user") { client.get("/Auth/Me") }

        for ((operation, elapsed) in timings) {
            println("%-32s %7d ms".format(operation, elapsed.toMillis()))
        }

        val slow = timings.filter { it.second >= BUDGET }.map { "${it.first} took ${it.second.toMillis()} ms" }
        assertTrue(slow.isEmpty(), slow.toString())
    }

    private companion object {
        const val EXISTING_BOOKINGS = 5000
        const val SUBSCRIBERS = 20
        val BUDGET: Duration = Duration.ofSeconds(1)
    }
}
