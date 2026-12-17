package app.bookaspace.endpoints

import app.bookaspace.endpoints.booking.PhoneBooking
import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.BookingTimes
import app.bookaspace.testing.BookingTimes.json
import app.bookaspace.testing.BookingTimes.midnight
import app.bookaspace.testing.DatabaseApiFactory
import app.bookaspace.testing.Users
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.assertStoredBookings
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach

/** The phone number sign-in's bookings, through the API. As with `[ClassDataSource]`, every test has a factory of its own. */
class BookingTests {
    private val factory = DatabaseApiFactory()

    private val client: HttpClient by lazy { factory.createClientFor(Users.BOOKER) }

    @AfterEach
    fun close() = factory.close()

    private fun existing(facility: String, start: OffsetDateTime, end: OffsetDateTime) =
        PhoneBooking(id = UUID.randomUUID(), facilityName = facility, title = "Existing", startDateTime = start, endDateTime = end, userPhone = Users.SAME_TEAM)

    private suspend fun create(facility: String, start: OffsetDateTime, end: OffsetDateTime): HttpResponse =
        client.postJson(
            "/Booking",
            """{"title":"Workshop","facilityName":"$facility","startDateTime":"${json(start)}","endDateTime":"${json(end)}"}""",
        )

    private suspend fun list(who: HttpClient = client): JsonArray = who.get("/Booking").json().jsonArray

    private fun idOf(response: JsonElement) = UUID.fromString(response.jsonObject.getValue("id").jsonPrimitive.content)

    private suspend fun shownStart(id: UUID): OffsetDateTime =
        OffsetDateTime.parse(client.get("/Booking/$id").json().jsonObject.getValue("startDateTime").jsonPrimitive.content)

    @Test
    fun `Bookings are shown in the organisation's time zone`() = runBlocking {
        val id = idOf(create("Field", midnight(10).plusHours(8), midnight(10).plusHours(10)).json())

        val start = shownStart(id)

        assertEquals(midnight(10).plusHours(8).toInstant(), start.toInstant())
        assertEquals(BookingTimes.SINGAPORE, start.offset)
    }

    @Test
    fun `A time zone that is not known shows times in UTC`() = runBlocking {
        val id = idOf(create("Field", midnight(10).plusHours(8), midnight(10).plusHours(10)).json())
        factory.repos.tenants.save(factory.repos.tenants.find(factory.tenantId)!!.copy(timeZone = "Not/AZone"))

        val start = shownStart(id)

        assertEquals(midnight(10).plusHours(8).toInstant(), start.toInstant())
        assertEquals(ZoneOffset.UTC, start.offset)
    }

    @Test
    fun `A booking by someone who has left is still listed with their number and no user`() = runBlocking {
        val id = idOf(create("Field", midnight(10).plusHours(8), midnight(10).plusHours(10)).json())
        val booker = factory.repos.members.find(factory.memberIdOf(Users.BOOKER))!!
        factory.repos.members.save(booker.copy(status = MemberStatus.Removed))

        val listed = factory.createClientFor(Users.ADMIN).get("/Booking") { parameter("userPhone", Users.BOOKER) }.json().jsonArray.single().jsonObject

        assertEquals(id.toString(), listed.getValue("id").jsonPrimitive.content)
        assertEquals(JsonNull, listed.getValue("user"))
    }

    @Test
    fun `Created, updated and deleted bookings are listed straight away`() = runBlocking {
        list()

        val created = create("Field", midnight(3).plusHours(8), midnight(3).plusHours(10))
        created.assertStatus(HttpStatusCode.Created)
        val id = idOf(created.json())

        val listed = list().single().jsonObject
        assertEquals(id.toString(), listed.getValue("id").jsonPrimitive.content)
        assertEquals("Workshop", listed.getValue("title").jsonPrimitive.content)
        assertEquals("Sam Booker", listed.getValue("user").jsonObject.getValue("name").jsonPrimitive.content)

        val updated = client.postJson("/Booking/$id", """{"title":"Workshop plan"}""")
        updated.assertStatus(HttpStatusCode.Created)
        val relisted = list().single().jsonObject
        assertEquals("Workshop plan", relisted.getValue("title").jsonPrimitive.content)
        assertEquals("Workshop plan", client.get("/Booking/$id").json().jsonObject.getValue("title").jsonPrimitive.content)

        val deleted = client.deleteIt("/Booking/$id")
        deleted.assertStatus(HttpStatusCode.NoContent)
        assertTrue(list().isEmpty())
        client.get("/Booking/$id").assertStatus(HttpStatusCode.NotFound)

        factory.assertStoredBookings(0)
    }

    @Test
    fun `Bookings by people who are no longer members are still listed`() = runBlocking {
        val orphaned = existing("Eiger", midnight(5), midnight(6)).copy(userPhone = "6500000000")
        factory.addBookings(listOf(orphaned, existing("Field", midnight(5), midnight(6))))

        val bookings = list()

        assertEquals(2, bookings.size)
        assertEquals(JsonNull, bookings.single { it.jsonObject.getValue("id").jsonPrimitive.content == orphaned.id.toString() }.jsonObject.getValue("user"))
    }

    @Test
    fun `Bookings are compressed`() = runBlocking {
        factory.addBooking(existing("Eiger", midnight(5), midnight(6)))

        // With gzip: Brotli is dropped, as Ktor has no encoder for it
        val response = client.get("/Booking") { header(HttpHeaders.AcceptEncoding, "gzip") }

        response.assertStatus(HttpStatusCode.OK)
        assertEquals(listOf("gzip"), response.headers.getAll(HttpHeaders.ContentEncoding))
    }

    @Test
    fun `Responds without waiting for notifications to be sent`() = runBlocking {
        factory.telegram.pause()
        val timeout = 5_000L

        val created = withTimeout(timeout) { create("Field", midnight(3).plusHours(8), midnight(3).plusHours(10)) }
        created.assertStatus(HttpStatusCode.Created)
        val id = idOf(created.json())

        val updated = withTimeout(timeout) { client.postJson("/Booking/$id", """{"title":"Workshop plan"}""") }
        updated.assertStatus(HttpStatusCode.Created)

        val deleted = withTimeout(timeout) { client.deleteIt("/Booking/$id") }
        deleted.assertStatus(HttpStatusCode.NoContent)

        assertTrue(factory.telegram.messages.isEmpty())
        factory.telegram.resume()

        // The booker, their team and the "All" group hear about each change, in order
        val messages = factory.telegram.waitForMessages(9)
        assertEquals(9, messages.size)
        assertTrue(messages.take(3).all { it.text.contains("CREATED") })
        assertTrue(messages.drop(3).take(3).all { it.text.contains("UPDATED") })
        assertTrue(messages.drop(6).all { it.text.contains("CANCELLED") })
    }

    @Test
    fun `Admins see, edit and delete bookings`() = runBlocking {
        val admin = factory.createClientFor(Users.ADMIN)
        val existing = existing("Eiger", midnight(5), midnight(6))
        factory.addBooking(existing)

        val listed = admin.get("/Admin/Bookings").json().jsonArray.single().jsonObject
        assertEquals("Alex Teammate", listed.getValue("user").jsonObject.getValue("name").jsonPrimitive.content)

        val edited = admin.putJson("/Admin/Bookings/${existing.id}", """{"title":"Edited"}""")
        edited.assertStatus(HttpStatusCode.OK)
        val relisted = list().single().jsonObject
        assertEquals("Edited", relisted.getValue("title").jsonPrimitive.content)

        val deleted = admin.deleteIt("/Admin/Bookings/${existing.id}")
        deleted.assertStatus(HttpStatusCode.NoContent)
        assertTrue(list().isEmpty())
        factory.assertStoredBookings(0)

        // The booker, their team and the "All" group hear about both changes
        assertEquals(6, factory.telegram.waitForMessages(6).size)
    }
}
