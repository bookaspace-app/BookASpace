package app.bookaspace.endpoints.tenants

import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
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
    /** Two teams and two facilities, four people, and three bookings in a day. */
    private val factory =
        ClerkApiFactory().also {
            it.useSetting("bookaspace.limits.maxTeams", "2")
            it.useSetting("bookaspace.limits.maxFacilities", "2")
            it.useSetting("bookaspace.limits.maxMembers", "4")
            it.useSetting("bookaspace.limits.maxBookingsPerDay", "3")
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
        return """{"title":"Lesson","slots":$list}"""
    }


    @Test
    fun `An organisation can only have so many teams and can have another once one is deleted`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val made = mutableListOf<UUID>()
        for (name in listOf("Design", "Support")) {
            val response = org.admin.postJson("/t/${org.slug}/teams", jsonOf("name" to name))
            response.assertStatus(HttpStatusCode.Created)
            made += response.id()
        }

        val over = org.admin.postJson("/t/${org.slug}/teams", jsonOf("name" to "Ops"))
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.text().contains("team-limit"))
        assertEquals(2, factory.repos.tenants.teams(org.tenantId).size)

        // Another organisation has its own
        other.admin.postJson("/t/${other.slug}/teams", jsonOf("name" to "Design")).assertStatus(HttpStatusCode.Created)

        org.admin.deleteIt("/t/${org.slug}/teams/${made[0]}").ensureSuccess()
        org.admin.postJson("/t/${org.slug}/teams", jsonOf("name" to "Ops")).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `An organisation can only have so many facilities and can have another once one is deleted`() = runBlocking {
        val org = factory.createOrg()
        val made = mutableListOf<UUID>()
        for (name in listOf("Hall", "Gym")) {
            val response = org.admin.postJson("/t/${org.slug}/facilities", jsonOf("name" to name, "availableToAll" to true))
            response.assertStatus(HttpStatusCode.Created)
            made += response.id()
        }

        val over = org.admin.postJson("/t/${org.slug}/facilities", jsonOf("name" to "Field", "availableToAll" to true))
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.text().contains("facility-limit"))
        assertEquals(2, factory.repos.facilities.ofTenant(org.tenantId).size)

        org.admin.deleteIt("/t/${org.slug}/facilities/${made[0]}").ensureSuccess()
        org.admin.postJson("/t/${org.slug}/facilities", jsonOf("name" to "Field", "availableToAll" to true)).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `An organisation can only have so many people counting those waiting and those added but not those removed`() = runBlocking {
        val org = factory.createOrg()
        // The founder is one, somebody waiting to be let in is another, and two are added by their phone numbers
        org.addMember("Waiting", status = MemberStatus.Pending)
        org.admin.postJson("/t/${org.slug}/members", jsonOf("displayName" to "One", "phone" to "+6590000001")).assertStatus(HttpStatusCode.Created)
        val last = org.admin.postJson("/t/${org.slug}/members", jsonOf("displayName" to "Two", "phone" to "+6590000002"))
        last.assertStatus(HttpStatusCode.Created)

        val over = org.admin.postJson("/t/${org.slug}/members", jsonOf("displayName" to "Three", "phone" to "+6590000003"))
        over.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(over.text().contains("member-limit"))
        assertEquals(4, factory.repos.members.ofTenant(org.tenantId).size)

        // Somebody removed no longer counts
        val lastId = last.id()
        org.admin
            .putJson("/t/${org.slug}/members/$lastId", jsonOf("displayName" to "Two", "phone" to "+6590000002", "membership" to "Removed"))
            .ensureSuccess()
        org.admin.postJson("/t/${org.slug}/members", jsonOf("displayName" to "Three", "phone" to "+6590000003")).assertStatus(HttpStatusCode.Created)

        // ... and letting them back in is one more
        val back = org.admin.putJson("/t/${org.slug}/members/$lastId", jsonOf("displayName" to "Two", "phone" to "+6590000002", "membership" to "In"))
        back.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(back.text().contains("member-limit"))
        assertEquals(MemberStatus.Removed, factory.repos.members.find(lastId)!!.status)
    }

    @Test
    fun `Somebody joining with a link is refused when it is full and the link is not used up by it`() = runBlocking {
        val org = factory.createOrg()
        repeat(3) { org.addMember("Member $it") }

        val invite = org.admin.postJson("/t/${org.slug}/invites", "{}")
        val body = invite.json()
        val token = body.str("token")!!
        val person = factory.clientFor(ClerkApiFactory.newUserId(), "Late Comer")

        val joined = person.postJson("/invites/$token/accept", "{}")

        joined.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(joined.text().contains("member-limit"))
        assertEquals(4, factory.repos.members.ofTenant(org.tenantId).size)
        assertEquals(0, factory.repos.members.findInvite(org.tenantId, body.guid("id"))!!.uses)
    }

    @Test
    fun `An organisation can only make so many bookings in a day however they are asked for`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")

        org.admin.postJson("/t/${org.slug}/bookings", book(hall, 2 to 9, 2 to 11)).assertStatus(HttpStatusCode.Created)

        // Two more would be four: none of them are made, not one
        val batch = org.admin.postJson("/t/${org.slug}/bookings", book(hall, 3 to 9, 3 to 11))
        batch.assertStatus(HttpStatusCode.Forbidden)
        assertTrue(batch.text().contains("booking-limit"))
        assertEquals(2, factory.repos.bookings.countActive(org.tenantId))

        // One more is three, which is allowed, and the next is not
        org.admin.postJson("/t/${org.slug}/bookings", book(hall, 4 to 9)).assertStatus(HttpStatusCode.Created)
        org.admin.postJson("/t/${org.slug}/bookings", book(hall, 5 to 9)).assertStatus(HttpStatusCode.Forbidden)
        assertEquals(3, factory.repos.bookings.countActive(org.tenantId))
    }

    @Test
    fun `Bookings that were cancelled still count and those from before the last day do not`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val ids = mutableListOf<UUID>()
        for (day in listOf(2, 3, 4)) {
            val made = org.admin.postJson("/t/${org.slug}/bookings", book(hall, day to 9))
            made.assertStatus(HttpStatusCode.Created)
            ids += made.json().items().single().guid("id")
        }

        org.admin.deleteIt("/t/${org.slug}/bookings/${ids[0]}").ensureSuccess()
        org.admin.postJson("/t/${org.slug}/bookings", book(hall, 5 to 9)).assertStatus(HttpStatusCode.Forbidden)

        // Made two days ago, so it doesn't count any more
        val earlier = factory.repos.bookings.find(org.tenantId, ids[0])!!
        factory.repos.bookings.save(earlier.copy(createdAt = Instant.now().minus(2, ChronoUnit.DAYS)))
        org.admin.postJson("/t/${org.slug}/bookings", book(hall, 5 to 9)).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `What one organisation has or has made does not count against another`() = runBlocking {
        val busy = factory.createOrg()
        val quiet = factory.createOrg()
        val hall = busy.addFacility("Hall")
        val quietHall = quiet.addFacility("Hall")
        busy.admin.postJson("/t/${busy.slug}/bookings", book(hall, 2 to 9, 2 to 11, 2 to 13)).assertStatus(HttpStatusCode.Created)

        quiet.admin.postJson("/t/${quiet.slug}/bookings", book(quietHall, 2 to 9, 2 to 11, 2 to 13)).assertStatus(HttpStatusCode.Created)
    }
}
