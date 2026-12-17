package app.bookaspace.fbs.endpoints.tenants

import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.deleteIt
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import app.bookaspace.fbs.testing.putJson
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** What one organisation can have, and make in a day, so that it can't use up what they all share. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QuotaTests {
    /** Two units and two facilities, four people, and three bookings in a day. */
    private val factory =
        ClerkFbsApiFactory().also {
            it.useSetting("Limits:MaxUnits", "2")
            it.useSetting("Limits:MaxFacilities", "2")
            it.useSetting("Limits:MaxMembers", "4")
            it.useSetting("Limits:MaxBookingsPerDay", "3")
        }

    @AfterAll
    fun close() = factory.close()

    private val singapore = ZoneOffset.ofHours(8)

    private fun at(daysAhead: Int, hour: Int): OffsetDateTime {
        val day = Instant.now().atZone(ZoneId.of("Asia/Singapore")).toLocalDate().plusDays(daysAhead.toLong())
        return day.atStartOfDay().plusHours(hour.toLong()).atOffset(singapore)
    }

    private fun book(facilityId: UUID, vararg slots: Pair<Int, Int>): String {
        val list =
            slots.joinToString(",", "[", "]") { (days, hour) ->
                """{"facilityId":"$facilityId","startDateTime":"${DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at(days, hour))}","endDateTime":"${DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at(days, hour + 1))}"}"""
            }
        return """{"conduct":"Lesson","slots":$list}"""
    }

    private suspend fun count(table: String, tenantId: UUID): Long = factory.db.count("SELECT COUNT(*) FROM $table WHERE TenantId = ?", tenantId)

    @Test
    fun `An organisation can only have so many units and can have another once one is deleted`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val made = mutableListOf<UUID>()
        for (name in listOf("Alpha", "Bravo")) {
            val response = org.admin.postJson("/t/${org.slug}/Units", jsonOf("name" to name))
            response.assertStatus(HttpStatusCode.Created)
            made += response.id()
        }

        val over = org.admin.postJson("/t/${org.slug}/Units", jsonOf("name" to "Charlie"))
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.text().contains("unit-limit"))
        assertEquals(2, count("Unit", org.tenantId))

        // Another organisation has its own
        other.admin.postJson("/t/${other.slug}/Units", jsonOf("name" to "Alpha")).assertStatus(HttpStatusCode.Created)

        org.admin.deleteIt("/t/${org.slug}/Units/${made[0]}").ensureSuccess()
        org.admin.postJson("/t/${org.slug}/Units", jsonOf("name" to "Charlie")).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `An organisation can only have so many facilities and can have another once one is deleted`() = runBlocking {
        val org = factory.createOrg()
        val made = mutableListOf<UUID>()
        for (name in listOf("Hall", "Gym")) {
            val response = org.admin.postJson("/t/${org.slug}/Facilities", jsonOf("name" to name, "availableToAll" to true))
            response.assertStatus(HttpStatusCode.Created)
            made += response.id()
        }

        val over = org.admin.postJson("/t/${org.slug}/Facilities", jsonOf("name" to "Field", "availableToAll" to true))
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.text().contains("facility-limit"))
        assertEquals(2, count("Facility", org.tenantId))

        org.admin.deleteIt("/t/${org.slug}/Facilities/${made[0]}").ensureSuccess()
        org.admin.postJson("/t/${org.slug}/Facilities", jsonOf("name" to "Field", "availableToAll" to true)).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `An organisation can only have so many people counting those waiting and those added but not those removed`() = runBlocking {
        val org = factory.createOrg()
        // The founder is one, somebody waiting to be let in is another, and two are added by their phone numbers
        org.addMember("Waiting", status = app.bookaspace.fbs.members.MemberStatus.Pending)
        org.admin.postJson("/t/${org.slug}/Members", jsonOf("displayName" to "One", "phone" to "+6590000001")).assertStatus(HttpStatusCode.Created)
        val last = org.admin.postJson("/t/${org.slug}/Members", jsonOf("displayName" to "Two", "phone" to "+6590000002"))
        last.assertStatus(HttpStatusCode.Created)

        val over = org.admin.postJson("/t/${org.slug}/Members", jsonOf("displayName" to "Three", "phone" to "+6590000003"))
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.text().contains("member-limit"))
        assertEquals(4, count("TenantMember", org.tenantId))

        // Somebody removed no longer counts
        val lastId = last.id()
        org.admin
            .putJson("/t/${org.slug}/Members/$lastId", jsonOf("displayName" to "Two", "phone" to "+6590000002", "membership" to "Removed"))
            .ensureSuccess()
        org.admin.postJson("/t/${org.slug}/Members", jsonOf("displayName" to "Three", "phone" to "+6590000003")).assertStatus(HttpStatusCode.Created)

        // ... and letting them back in is one more
        val back = org.admin.putJson("/t/${org.slug}/Members/$lastId", jsonOf("displayName" to "Two", "phone" to "+6590000002", "membership" to "In"))
        back.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(back.text().contains("member-limit"))
        val status = factory.db.queryOne("SELECT Status FROM TenantMember WHERE Id = ?", lastId) { it.intEnum<MemberStatus>("Status") }
        assertEquals(MemberStatus.Removed, status)
    }

    @Test
    fun `Somebody joining with a link is refused when it is full and the link is not used up by it`() = runBlocking {
        val org = factory.createOrg()
        repeat(3) { org.addMember("Member $it") }

        val invite = org.admin.postJson("/t/${org.slug}/Invites", "{}")
        val body = invite.json()
        val token = body.str("token")!!
        val person = factory.clientFor(ClerkFbsApiFactory.newUserId(), "Late Comer")

        val joined = person.postJson("/Invites/$token/Accept", "{}")

        joined.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(joined.text().contains("member-limit"))
        assertEquals(4, count("TenantMember", org.tenantId))
        assertEquals(0, factory.db.queryOne("SELECT Uses FROM TenantInvite WHERE Id = ?", body.guid("id")) { it.int(1) })
    }

    @Test
    fun `An organisation can only make so many bookings in a day however they are asked for`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")

        org.admin.postJson("/t/${org.slug}/Bookings", book(hall, 2 to 9, 2 to 11)).assertStatus(HttpStatusCode.Created)

        // Two more would be four: none of them are made, not one
        val batch = org.admin.postJson("/t/${org.slug}/Bookings", book(hall, 3 to 9, 3 to 11))
        batch.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(batch.text().contains("booking-limit"))
        assertEquals(2, count("Booking", org.tenantId))

        // One more is three, which is allowed, and the next is not
        org.admin.postJson("/t/${org.slug}/Bookings", book(hall, 4 to 9)).assertStatus(HttpStatusCode.Created)
        org.admin.postJson("/t/${org.slug}/Bookings", book(hall, 5 to 9)).assertStatus(HttpStatusCode.Forbidden)
        assertEquals(3, count("Booking", org.tenantId))
    }

    @Test
    fun `Bookings that were cancelled still count and those from before the last day do not`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val ids = mutableListOf<UUID>()
        for (day in listOf(2, 3, 4)) {
            val made = org.admin.postJson("/t/${org.slug}/Bookings", book(hall, day to 9))
            made.assertStatus(HttpStatusCode.Created)
            ids += made.json().items().single().guid("id")
        }

        org.admin.deleteIt("/t/${org.slug}/Bookings/${ids[0]}").ensureSuccess()
        org.admin.postJson("/t/${org.slug}/Bookings", book(hall, 5 to 9)).assertStatus(HttpStatusCode.Forbidden)

        // Made two days ago, so it doesn't count any more
        factory.db.execute("UPDATE Booking SET CreatedAt = ? WHERE Id = ?", Instant.now().minus(2, ChronoUnit.DAYS), ids[0])
        org.admin.postJson("/t/${org.slug}/Bookings", book(hall, 5 to 9)).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `What one organisation has or has made does not count against another`() = runBlocking {
        val busy = factory.createOrg()
        val quiet = factory.createOrg()
        val hall = busy.addFacility("Hall")
        val quietHall = quiet.addFacility("Hall")
        busy.admin.postJson("/t/${busy.slug}/Bookings", book(hall, 2 to 9, 2 to 11, 2 to 13)).assertStatus(HttpStatusCode.Created)

        quiet.admin.postJson("/t/${quiet.slug}/Bookings", book(quietHall, 2 to 9, 2 to 11, 2 to 13)).assertStatus(HttpStatusCode.Created)
    }
}
