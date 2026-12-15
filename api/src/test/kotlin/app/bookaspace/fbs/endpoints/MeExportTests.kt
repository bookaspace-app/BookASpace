package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TelegramLink
import app.bookaspace.fbs.data.entities.TelegramLinks
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/**
 * A copy of what is kept, for whoever it is about: `/Me/Export`. (The C# `ExportTests` also has the copy of an organisation, which is `OrgExportTests`.)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MeExportTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun at(day: Int, hour: Int): String =
        LocalDate.now(ZoneOffset.UTC).plusDays(day.toLong()).atStartOfDay(ZoneOffset.UTC).plusHours(hour.toLong()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun booking(facilityId: UUID, day: Int, conduct: String = "Lesson"): String =
        """{"conduct":"$conduct","description":"Room 2","pocName":"LTA Contact","pocPhone":"+6591234567","slots":[{"facilityId":"$facilityId","startDateTime":"${at(day, 2)}","endDateTime":"${at(day, 3)}"}]}"""

    private suspend fun book(client: HttpClient, slug: String, facilityId: UUID, day: Int, conduct: String = "Lesson"): UUID {
        val response = client.postJson("/t/$slug/Bookings", booking(facilityId, day, conduct))
        response.assertStatus(HttpStatusCode.Created)
        return UUID.fromString(response.json().jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
    }

    private fun ids(array: JsonElement): List<UUID> = array.jsonArray.map { UUID.fromString(it.jsonObject.getValue("id").jsonPrimitive.content) }

    private fun assertEquivalent(expected: List<Any>, actual: List<Any>) = assertEquals(expected.map { it.toString() }.sorted(), actual.map { it.toString() }.sorted())

    @Test
    fun `A person can download what is kept about them across organisations and nothing about anybody else`() = runBlocking {
        val first = factory.createOrg(orgName = "First Org")
        val second = factory.createOrg(orgName = "Second Org")
        val unit = first.addUnit("Alpha")
        val hall = first.addFacility("Hall")
        @Suppress("UNUSED_VARIABLE") val field = second.addFacility("Field")
        val (person, memberId) = first.addMember("Sam Tan", unitId = unit, phone = "+6590000001")
        val accountId = factory.accountIdOf(person)
        val (stranger, _) = first.addMember("Somebody Else", phone = "+6590000002")
        val strangerBooking = book(stranger, first.slug, hall, 8, "Not Sam's")

        // They are in a second organisation too, waiting to be let in, and have linked Telegram
        factory.db.insert(TenantMembers, TenantMember(id = UUID.randomUUID(), tenantId = second.tenantId, userId = accountId, displayName = "Sam T", status = MemberStatus.Pending))
        factory.db.insert(TelegramLinks, TelegramLink(id = UUID.randomUUID(), userId = accountId, chatId = "424242", linkedAt = Instant.now()))
        val kept = book(person, first.slug, hall, 3, "Circuit")
        val cancelled = book(person, first.slug, hall, 4, "Cancelled one")
        assertTrue(person.deleteIt("/t/${first.slug}/Bookings/$cancelled").status.value in 200..299)
        // Somebody else's booking that they changed: an admin, in their organisation, cancelling it
        factory.db.execute("UPDATE TenantMember SET Role = ? WHERE Id = ?", MemberRole.Admin, memberId)
        assertTrue(person.deleteIt("/t/${first.slug}/Bookings/$strangerBooking").status.value in 200..299)

        val response = person.get("/Me/Export")

        response.assertStatus(HttpStatusCode.OK)
        assertTrue(response.headers[HttpHeaders.ContentDisposition]!!.startsWith("attachment"))
        val text = response.bodyAsText()
        val body = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
        assertEquals(accountId.toString(), body.getValue("account").jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals("Sam Tan", body.getValue("account").jsonObject.getValue("name").jsonPrimitive.content)
        assertTrue(body.getValue("telegram").jsonObject.getValue("linked").jsonPrimitive.content.toBoolean())
        assertEquals("424242", body.getValue("telegram").jsonObject.getValue("chatId").jsonPrimitive.content)

        val memberships = body.getValue("memberships").jsonArray.map { it.jsonObject }
        assertEquivalent(listOf("First Org", "Second Org"), memberships.map { it.getValue("organizationName").jsonPrimitive.content })
        val inFirst = memberships.single { it.getValue("organizationSlug").jsonPrimitive.content == first.slug }
        assertEquals("Alpha", inFirst.getValue("unit").jsonPrimitive.content)
        assertEquals("+6590000001", inFirst.getValue("phone").jsonPrimitive.content)
        assertEquals("Pending", memberships.single { it.getValue("organizationSlug").jsonPrimitive.content == second.slug }.getValue("status").jsonPrimitive.content)

        // What they booked, cancelled or not, with who to contact as it was written; and not what somebody else booked
        val bookings = body.getValue("bookings")
        assertEquivalent(listOf(kept, cancelled), ids(bookings))
        val keptEntry = bookings.jsonArray.map { it.jsonObject }.single { it.getValue("id").jsonPrimitive.content == kept.toString() }
        assertEquals("Hall", keptEntry.getValue("facility").jsonPrimitive.content)
        assertEquals("LTA Contact", keptEntry.getValue("pocName").jsonPrimitive.content)
        val cancelledEntry = bookings.jsonArray.map { it.jsonObject }.single { it.getValue("id").jsonPrimitive.content == cancelled.toString() }
        val cancelledAt = cancelledEntry.getValue("cancelledAt")
        assertTrue(cancelledAt is JsonPrimitive && cancelledAt.isString)

        // What they changed of somebody else's is only that it was, and when: not what it was for
        val others = body.getValue("othersBookingsTheyChanged")
        assertEquivalent(listOf(strangerBooking), ids(others))
        assertEquals("cancelled", others.jsonArray[0].jsonObject.getValue("what").jsonPrimitive.content)
        assertFalse(text.contains("Not Sam's"))
        assertFalse(text.contains("Somebody Else"))
        assertFalse(text.contains("+6590000002"))
    }

    @Test
    fun `Somebody with no organisation gets their account and nothing else and it needs signing in`() = runBlocking {
        val person = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Lonely Person")

        val body = person.get("/Me/Export").json().jsonObject

        assertEquals("Lonely Person", body.getValue("account").jsonObject.getValue("name").jsonPrimitive.content)
        assertFalse(body.getValue("telegram").jsonObject.getValue("linked").jsonPrimitive.content.toBoolean())
        assertEquals(0, body.getValue("memberships").jsonArray.size)
        assertEquals(0, body.getValue("bookings").jsonArray.size)

        val nobody = factory.createClient()
        assertEquals(HttpStatusCode.Unauthorized, nobody.get("/Me/Export").status)
    }

    @Test
    fun `It is limited for each person and one person using theirs up leaves another theirs`() = runBlocking {
        val busy = factory.clientFor(ClerkFbsApiFactory.newUserId())
        val other = factory.clientFor(ClerkFbsApiFactory.newUserId())

        repeat(5) { assertEquals(HttpStatusCode.OK, busy.get("/Me/Export").status) }

        val over = busy.get("/Me/Export")
        assertEquals(HttpStatusCode.TooManyRequests, over.status)
        assertNotNull(over.headers["Retry-After"])
        assertEquals(HttpStatusCode.OK, other.get("/Me/Export").status)
    }
}
