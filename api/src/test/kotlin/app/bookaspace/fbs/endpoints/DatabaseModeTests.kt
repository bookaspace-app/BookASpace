package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.CalendarConnection
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.data.entities.OutboxMessage
import app.bookaspace.fbs.data.entities.OutboxMessages
import app.bookaspace.fbs.data.entities.OutboxStatus
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.testing.BookingTimes.json
import app.bookaspace.fbs.testing.BookingTimes.midnight
import app.bookaspace.fbs.testing.DatabaseFbsApiFactory
import app.bookaspace.fbs.testing.FakeGoogle
import app.bookaspace.fbs.testing.Users
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach

/**
 * Booking with the phone number sign-in: everything is in the database, and Google is only asked anything to copy
 * bookings to a calendar that was connected.
 */
class DatabaseModeTests {
    private val factory = DatabaseFbsApiFactory()

    @AfterEach
    fun close() = factory.close()

    private fun field(from: Int = 8, to: Int = 10, extra: String = "") =
        """{"conduct":"Range","facilityName":"Field","startDateTime":"${json(midnight(3).plusHours(from.toLong()))}","endDateTime":"${json(midnight(3).plusHours(to.toLong()))}"$extra}"""

    private fun idOf(body: kotlinx.serialization.json.JsonElement) = UUID.fromString(body.jsonObject.getValue("id").jsonPrimitive.content)

    @Test
    fun `Booking without a calendar asks nothing of google`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)

        client.get("/Facility").assertStatus(HttpStatusCode.OK)
        val created = client.postJson("/Booking", field(extra = ""","pocName":"CPT Booker","pocPhone":"6591234567""""))
        created.assertStatus(HttpStatusCode.Created)
        val id = idOf(created.json())
        client.get("/Booking").assertStatus(HttpStatusCode.OK)
        client.postJson("/Booking/$id", """{"conduct":"Range practice"}""").assertStatus(HttpStatusCode.Created)
        client.deleteIt("/Booking/$id").assertStatus(HttpStatusCode.NoContent)

        assertTrue(factory.google.requests.isEmpty())
    }

    @Test
    fun `The point of contact is kept with the booking and the booker stays theirs`() = runBlocking {
        val booker = factory.createClientFor(Users.BOOKER)
        val created = booker.postJson("/Booking", field(extra = ""","pocName":"SGT Someone Else","pocPhone":"6598765432""""))
        val id = idOf(created.json())

        // Someone in the same unit changes it
        val colleague = factory.createClientFor(Users.SAME_UNIT)
        colleague.postJson("/Booking/$id", """{"conduct":"Range practice","pocName":"SGT Someone Else","pocPhone":"6598765432"}""").assertStatus(HttpStatusCode.Created)

        val row = factory.db.find(Bookings, id)!!
        val members = factory.db.select(TenantMembers, "WHERE TenantId = ?", factory.tenantId)
        assertEquals("SGT Someone Else", row.pocName)
        assertEquals("6598765432", row.pocPhone)
        assertEquals("CPT Booker", members.single { it.id == row.bookedByMemberId }.displayName)
        assertEquals("LTA Same Unit", members.single { it.id == row.updatedByMemberId }.displayName)
        val listed = booker.get("/Booking").json().jsonArray.single().jsonObject
        assertEquals("CPT Booker", listed.getValue("user").jsonObject.getValue("name").jsonPrimitive.content)
    }

    @Test
    fun `A cancelled booking stays in the database`() = runBlocking {
        val client = factory.createClientFor(Users.BOOKER)
        val created = client.postJson("/Booking", field())
        val id = idOf(created.json())

        client.deleteIt("/Booking/$id").assertStatus(HttpStatusCode.NoContent)

        val row = factory.db.find(Bookings, id)!!
        assertNotNull(row.cancelledAt)
        client.get("/Booking/$id").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `A telegram outage is ridden out without telling anyone twice`() = runBlocking {
        factory.telegram.failingChatIds.add(1003)
        val client = factory.createClientFor(Users.BOOKER)

        val created = client.postJson("/Booking", field())
        created.assertStatus(HttpStatusCode.Created)

        // The two whose chats work are told at once, and the message is put back to try the third again later
        factory.telegram.waitForMessages(2)
        val tenantId = factory.tenantId
        var message: OutboxMessage? = null
        val deadline = Instant.now().plusSeconds(10)
        while (Instant.now().isBefore(deadline) && message?.lastError == null) {
            delay(100)
            message = factory.db.select(OutboxMessages, "WHERE TenantId = ?", tenantId).single()
        }

        assertEquals(OutboxStatus.Pending, message!!.status)
        assertNotNull(message.lastError)
        assertEquals(setOf(1001L, 1002L), factory.telegram.messages.map { it.chatId }.toSet())
        assertEquals(2, factory.telegram.messages.size)

        factory.telegram.failingChatIds.clear()
        factory.db.execute("UPDATE OutboxMessage SET NextAttemptAt = ? WHERE TenantId = ?", Instant.now().minus(1, ChronoUnit.MINUTES), tenantId)
        factory.telegram.waitForMessages(3)
        delay(500)

        // Each told once, including those told before it failed
        assertEquals(setOf(1001L, 1002L, 1003L), factory.telegram.messages.map { it.chatId }.toSet())
        assertEquals(3, factory.telegram.messages.size)
        assertEquals(OutboxStatus.Done, factory.db.select(OutboxMessages, "WHERE TenantId = ?", tenantId).single().status)
    }

    @Test
    fun `Bookings are copied to the tenant's calendar when it has one`() = runBlocking {
        factory.db.insert(CalendarConnections, CalendarConnection(id = UUID.randomUUID(), tenantId = factory.tenantId, calendarId = FakeGoogle.MAIN_CALENDAR))
        val client = factory.createClientFor(Users.BOOKER)

        val created = client.postJson("/Booking", field())
        val id = idOf(created.json())

        waitForEvents(1)
        val event = factory.google.events(FakeGoogle.MAIN_CALENDAR).single()
        assertEquals(id.toString().replace("-", ""), event.getValue("id").jsonPrimitive.content)
        assertEquals("Alpha Range", event.getValue("summary").jsonPrimitive.content)

        client.deleteIt("/Booking/$id").assertStatus(HttpStatusCode.NoContent)

        waitForEvents(0)
    }

    private suspend fun waitForEvents(count: Int) {
        val deadline = Instant.now().plusSeconds(10)
        while (factory.google.events(FakeGoogle.MAIN_CALENDAR).size != count && Instant.now().isBefore(deadline)) {
            delay(100)
        }

        assertEquals(count, factory.google.events(FakeGoogle.MAIN_CALENDAR).size)
    }
}
