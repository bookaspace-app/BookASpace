package app.bookaspace.fbs.calendarsync

import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.CalendarConnectionStatus
import app.bookaspace.fbs.data.entities.CalendarConnections
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Connecting an organization's Google Calendar from its settings, which takes a code read off the calendar. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrgCalendarTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun newCalendarId() = "cal-${UUID.randomUUID().toString().replace("-", "")}"

    private fun codeOn(calendarId: String): String {
        val summary =
            factory.google.events(calendarId)
                .single { (it["summary"]?.jsonPrimitive?.content ?: "").startsWith(CalendarVerification.SUMMARY_PREFIX) }
                .getValue("summary").jsonPrimitive.content
        return summary.substring(CalendarVerification.SUMMARY_PREFIX.length)
    }

    private suspend fun connections(tenantId: UUID) = factory.db.select(CalendarConnections, "WHERE TenantId = ?", tenantId)

    private suspend fun audited(tenantId: UUID, action: String) = factory.db.exists("SELECT 1 FROM AuditEntry WHERE TenantId = ? AND Action = ? LIMIT 1", tenantId, action)

    @Test
    fun `Nothing is connected and a member cannot connect one`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()

        val body = org.admin.get("/t/${org.slug}/Calendar").json().jsonObject
        assertEquals("None", body.getValue("status").jsonPrimitive.content)
        assertEquals(JsonNull, body.getValue("calendarId"))

        member.get("/t/${org.slug}/Calendar").assertStatus(HttpStatusCode.Forbidden)
        member.postJson("/t/${org.slug}/Calendar", """{"calendarId":"${newCalendarId()}"}""").assertStatus(HttpStatusCode.Forbidden)
        member.postJson("/t/${org.slug}/Calendar/Confirm", """{"code":"anything"}""").assertStatus(HttpStatusCode.Forbidden)
        member.deleteIt("/t/${org.slug}/Calendar").assertStatus(HttpStatusCode.Forbidden)
        assertTrue(connections(org.tenantId).isEmpty())
    }

    @Test
    fun `Asking to connect writes a code into the calendar and does not send the code back`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()

        val response = org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"$calendarId"}""")
        response.assertStatus(HttpStatusCode.OK)
        val text = response.bodyAsText()
        val body = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
        val code = codeOn(calendarId)

        assertEquals("Pending", body.getValue("status").jsonPrimitive.content)
        assertEquals(calendarId, body.getValue("calendarId").jsonPrimitive.content)
        assertTrue((body.getValue("verificationExpiresAt") as JsonPrimitive).isString)
        assertFalse(text.contains(code))
        assertEquals(8, code.length)

        val stored = connections(org.tenantId).single()
        assertEquals(CalendarConnectionStatus.Pending, stored.status)
        assertNotEquals(code, stored.verificationCodeHash)
        assertTrue(CalendarVerification.matches(stored.verificationCodeHash, code))
        assertTrue(audited(org.tenantId, "calendar.started"))
    }

    @Test
    fun `The code from the calendar connects it and bookings are queued`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()
        val memberId = factory.db.queryOne("SELECT Id FROM TenantMember WHERE TenantId = ? LIMIT 1", org.tenantId) { it.uuid(1) }!!
        factory.db.insert(
            Bookings,
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = org.addFacility("Hall"),
                startUtc = Instant.now().plus(1, ChronoUnit.HOURS),
                endUtc = Instant.now().plus(2, ChronoUnit.HOURS),
                conduct = "Parade",
                bookedByMemberId = memberId,
            ),
        )

        org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)
        val code = codeOn(calendarId)
        val confirmed = org.admin.postJson("/t/${org.slug}/Calendar/Confirm", """{"code":"${code.uppercase()}"}""")
        confirmed.assertStatus(HttpStatusCode.OK)
        assertEquals("Active", confirmed.json().jsonObject.getValue("status").jsonPrimitive.content)

        val stored = connections(org.tenantId).single()
        assertEquals(CalendarConnectionStatus.Active, stored.status)
        assertNull(stored.verificationCodeHash)
        assertFalse(factory.google.events(calendarId).any { it["id"]?.jsonPrimitive?.content == CalendarVerification.eventId(org.tenantId) })
        assertTrue(factory.db.count("SELECT COUNT(*) FROM OutboxMessage WHERE TenantId = ? AND Type = ?", org.tenantId, CalendarOutbox.MESSAGE_TYPE) > 0)
        assertTrue(audited(org.tenantId, "calendar.connected"))

        val again = org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"${newCalendarId()}"}""")
        again.assertStatus(HttpStatusCode.Conflict)
        assertContains(again.bodyAsText(), "calendar-connected")
    }

    @Test
    fun `A wrong code or one that has run out does not connect it`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()
        org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)

        val wrong = org.admin.postJson("/t/${org.slug}/Calendar/Confirm", """{"code":"not-the-code"}""")
        wrong.assertStatus(HttpStatusCode.BadRequest)
        assertContains(wrong.bodyAsText(), "code-wrong")
        assertEquals(CalendarConnectionStatus.Pending, connections(org.tenantId).single().status)

        factory.db.execute("UPDATE CalendarConnection SET VerificationExpiresAt = ? WHERE TenantId = ?", Instant.now().minus(1, ChronoUnit.MINUTES), org.tenantId)
        val expired = org.admin.postJson("/t/${org.slug}/Calendar/Confirm", """{"code":"${codeOn(calendarId)}"}""")
        expired.assertStatus(HttpStatusCode.BadRequest)
        assertContains(expired.bodyAsText(), "code-wrong")
        assertEquals(CalendarConnectionStatus.Pending, connections(org.tenantId).single().status)

        val none = org.admin.postJson("/t/${org.slug}/Calendar/Confirm", """{"code":" "}""")
        none.assertStatus(HttpStatusCode.BadRequest)
    }

    @Test
    fun `A calendar another organization has is refused until they stop`() = runBlocking {
        val first = factory.createOrg()
        val second = factory.createOrg()
        val calendarId = newCalendarId()
        first.admin.postJson("/t/${first.slug}/Calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)

        val taken = second.admin.postJson("/t/${second.slug}/Calendar", """{"calendarId":"$calendarId"}""")
        taken.assertStatus(HttpStatusCode.Conflict)
        assertContains(taken.bodyAsText(), "calendar-taken")
        assertTrue(connections(second.tenantId).isEmpty())

        first.admin.deleteIt("/t/${first.slug}/Calendar").assertStatus(HttpStatusCode.NoContent)
        assertEquals("None", first.admin.get("/t/${first.slug}/Calendar").json().jsonObject.getValue("status").jsonPrimitive.content)
        assertTrue(factory.google.events(calendarId).isEmpty())

        second.admin.postJson("/t/${second.slug}/Calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)
        assertTrue(audited(first.tenantId, "calendar.disconnected"))
    }

    @Test
    fun `What Google refuses or what is not a calendar id is not connected`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()
        org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"primary"}""").assertStatus(HttpStatusCode.BadRequest)

        factory.google.forbiddenCalendars.add(calendarId)
        try {
            val refused = org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"$calendarId"}""")
            refused.assertStatus(HttpStatusCode.BadRequest)
            assertContains(refused.bodyAsText(), "calendar-refused")
        } finally {
            factory.google.forbiddenCalendars.remove(calendarId)
        }

        val limitedId = newCalendarId()
        factory.google.rateLimitedCalendars.add(limitedId)
        try {
            val limited = org.admin.postJson("/t/${org.slug}/Calendar", """{"calendarId":"$limitedId"}""")
            limited.assertStatus(HttpStatusCode.ServiceUnavailable)
            assertContains(limited.bodyAsText(), "calendar-unavailable")
        } finally {
            factory.google.rateLimitedCalendars.remove(limitedId)
        }

        assertTrue(connections(org.tenantId).isEmpty())
    }
}
