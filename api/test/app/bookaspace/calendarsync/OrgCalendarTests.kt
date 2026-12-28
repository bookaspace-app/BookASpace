package app.bookaspace.calendarsync

import app.bookaspace.bookings.Booking
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.tenants.CalendarConnectionStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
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
    private val factory = ClerkApiFactory()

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

    private suspend fun connection(tenantId: UUID) = factory.repos.tenants.calendarConnection(tenantId)

    private suspend fun audited(tenantId: UUID, action: String) = factory.repos.audit.recent(tenantId, 100).any { it.action == action }

    @Test
    fun `Nothing is connected and a member cannot connect one`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()

        val body = org.admin.get("/t/${org.slug}/calendar").json().jsonObject
        assertEquals("None", body.getValue("status").jsonPrimitive.content)
        assertEquals(JsonNull, body.getValue("calendarId"))

        member.get("/t/${org.slug}/calendar").assertStatus(HttpStatusCode.Forbidden)
        member.postJson("/t/${org.slug}/calendar", """{"calendarId":"${newCalendarId()}"}""").assertStatus(HttpStatusCode.Forbidden)
        member.postJson("/t/${org.slug}/calendar/confirm", """{"code":"anything"}""").assertStatus(HttpStatusCode.Forbidden)
        member.deleteIt("/t/${org.slug}/calendar").assertStatus(HttpStatusCode.Forbidden)
        assertNull(connection(org.tenantId))
    }

    @Test
    fun `Asking to connect writes a code into the calendar and does not send the code back`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()

        val response = org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"$calendarId"}""")
        response.assertStatus(HttpStatusCode.OK)
        val text = response.bodyAsText()
        val body = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
        val code = codeOn(calendarId)

        assertEquals("Pending", body.getValue("status").jsonPrimitive.content)
        assertEquals(calendarId, body.getValue("calendarId").jsonPrimitive.content)
        assertTrue((body.getValue("verificationExpiresAt") as JsonPrimitive).isString)
        assertFalse(text.contains(code))
        assertEquals(8, code.length)

        val stored = connection(org.tenantId)!!
        assertEquals(CalendarConnectionStatus.Pending, stored.status)
        assertNotEquals(code, stored.verificationCodeHash)
        assertTrue(CalendarVerification.matches(stored.verificationCodeHash, code))
        assertTrue(audited(org.tenantId, "calendar.started"))
    }

    @Test
    fun `The code from the calendar connects it and bookings are queued`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()
        val (_, memberId) = org.addMember()
        factory.repos.bookings.insert(
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = org.addFacility("Hall"),
                startsAt = Instant.now().plus(1, ChronoUnit.HOURS),
                endsAt = Instant.now().plus(2, ChronoUnit.HOURS),
                title = "Team meeting",
                bookedByMemberId = memberId,
            ),
        )

        org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)
        val code = codeOn(calendarId)
        val confirmed = org.admin.postJson("/t/${org.slug}/calendar/confirm", """{"code":"${code.uppercase()}"}""")
        confirmed.assertStatus(HttpStatusCode.OK)
        assertEquals("Active", confirmed.json().jsonObject.getValue("status").jsonPrimitive.content)

        val stored = connection(org.tenantId)!!
        assertEquals(CalendarConnectionStatus.Active, stored.status)
        assertNull(stored.verificationCodeHash)
        assertFalse(factory.google.events(calendarId).any { it["id"]?.jsonPrimitive?.content == CalendarVerification.eventId(org.tenantId) })
        assertTrue(factory.repos.outbox.forTenant(org.tenantId).any { it.type == CalendarOutbox.MESSAGE_TYPE })
        assertTrue(audited(org.tenantId, "calendar.connected"))

        val again = org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"${newCalendarId()}"}""")
        again.assertStatus(HttpStatusCode.Conflict)
        assertContains(again.bodyAsText(), "calendar-connected")
    }

    @Test
    fun `A wrong code or one that has run out does not connect it`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()
        org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)

        val wrong = org.admin.postJson("/t/${org.slug}/calendar/confirm", """{"code":"not-the-code"}""")
        wrong.assertStatus(HttpStatusCode.BadRequest)
        assertContains(wrong.bodyAsText(), "code-wrong")
        assertEquals(CalendarConnectionStatus.Pending, connection(org.tenantId)!!.status)

        factory.repos.tenants.saveCalendarConnection(connection(org.tenantId)!!.copy(verificationExpiresAt = Instant.now().minus(1, ChronoUnit.MINUTES)))
        val expired = org.admin.postJson("/t/${org.slug}/calendar/confirm", """{"code":"${codeOn(calendarId)}"}""")
        expired.assertStatus(HttpStatusCode.BadRequest)
        assertContains(expired.bodyAsText(), "code-wrong")
        assertEquals(CalendarConnectionStatus.Pending, connection(org.tenantId)!!.status)

        val none = org.admin.postJson("/t/${org.slug}/calendar/confirm", """{"code":" "}""")
        none.assertStatus(HttpStatusCode.BadRequest)
    }

    @Test
    fun `A calendar another organization has is refused until they stop`() = runBlocking {
        val first = factory.createOrg()
        val second = factory.createOrg()
        val calendarId = newCalendarId()
        first.admin.postJson("/t/${first.slug}/calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)

        val taken = second.admin.postJson("/t/${second.slug}/calendar", """{"calendarId":"$calendarId"}""")
        taken.assertStatus(HttpStatusCode.Conflict)
        assertContains(taken.bodyAsText(), "calendar-taken")
        assertNull(connection(second.tenantId))

        first.admin.deleteIt("/t/${first.slug}/calendar").assertStatus(HttpStatusCode.NoContent)
        assertEquals("None", first.admin.get("/t/${first.slug}/calendar").json().jsonObject.getValue("status").jsonPrimitive.content)
        assertTrue(factory.google.events(calendarId).isEmpty())

        second.admin.postJson("/t/${second.slug}/calendar", """{"calendarId":"$calendarId"}""").assertStatus(HttpStatusCode.OK)
        assertTrue(audited(first.tenantId, "calendar.disconnected"))
    }

    @Test
    fun `What Google refuses or what is not a calendar id is not connected`() = runBlocking {
        val org = factory.createOrg()
        val calendarId = newCalendarId()
        org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"primary"}""").assertStatus(HttpStatusCode.BadRequest)

        factory.google.forbiddenCalendars.add(calendarId)
        try {
            val refused = org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"$calendarId"}""")
            refused.assertStatus(HttpStatusCode.BadRequest)
            assertContains(refused.bodyAsText(), "calendar-refused")
        } finally {
            factory.google.forbiddenCalendars.remove(calendarId)
        }

        val limitedId = newCalendarId()
        factory.google.rateLimitedCalendars.add(limitedId)
        try {
            val limited = org.admin.postJson("/t/${org.slug}/calendar", """{"calendarId":"$limitedId"}""")
            limited.assertStatus(HttpStatusCode.ServiceUnavailable)
            assertContains(limited.bodyAsText(), "calendar-unavailable")
        } finally {
            factory.google.rateLimitedCalendars.remove(limitedId)
        }

        assertNull(connection(org.tenantId))
    }
}
