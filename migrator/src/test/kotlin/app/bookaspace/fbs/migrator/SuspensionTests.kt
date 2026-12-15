package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantStatus
import app.bookaspace.fbs.migrator.commands.ListTenantsCommand
import app.bookaspace.fbs.migrator.commands.SuspendCommand
import app.bookaspace.fbs.tenancy.SuspensionOutcome
import app.bookaspace.fbs.tenancy.TenantSuspensions
import app.bookaspace.fbs.testing.ClerkFbsApiFactory
import app.bookaspace.fbs.testing.assertStatus
import app.bookaspace.fbs.testing.json
import app.bookaspace.fbs.testing.postJson
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Whoever runs the system stopping an organisation being used, and letting it be again. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SuspensionTests {
    private val factory = ClerkFbsApiFactory()

    @AfterAll
    fun close() = factory.close()

    private fun suspensions() = TenantSuspensions(factory.db)

    private fun command() = SuspendCommand(factory.db)

    private fun booking(facilityId: UUID): String {
        val day = LocalDate.now(ZoneOffset.UTC).plusDays(3).atStartOfDay().toInstant(ZoneOffset.UTC)
        return """{"conduct":"Lesson","slots":[{"facilityId":"$facilityId","startDateTime":"${day.plus(2, ChronoUnit.HOURS)}","endDateTime":"${day.plus(3, ChronoUnit.HOURS)}"}]}"""
    }

    private suspend fun count(table: String, tenantId: UUID): Long = factory.db.count("SELECT COUNT(*) FROM $table WHERE TenantId = ?", tenantId)

    @Test
    fun `A suspended organisation cannot be used by anybody in it and nothing in it is lost`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val (member, _) = org.addMember()
        val hall = org.addFacility("Hall")
        val invite = org.admin.postJson("/t/${org.slug}/Invites", "{}").json()
        val token = invite.str("token")!!
        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall))
        // A booking on a slot may not be on this one: what matters is that the count doesn't change
        val bookingsBefore = count("Booking", org.tenantId)
        val membersBefore = count("TenantMember", org.tenantId)

        assertEquals(0, command().suspend(org.slug))

        for (client in listOf(org.admin, member)) {
            for (route in listOf("/t/${org.slug}", "/t/${org.slug}/Bookings", "/t/${org.slug}/Facilities/Bookable")) {
                val response = client.get(route)
                response.assertStatus(HttpStatusCode.Forbidden)
                assertTrue(response.text().contains("unavailable"))
            }
        }

        org.admin.get("/t/${org.slug}/Settings").assertStatus(HttpStatusCode.Forbidden)
        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall)).assertStatus(HttpStatusCode.Forbidden)
        org.admin.postJson("/t/${org.slug}/Invites", "{}").assertStatus(HttpStatusCode.Forbidden)

        // Nobody new gets in with a link, and it looks as if the link was never there
        val newcomer = factory.clientFor(ClerkFbsApiFactory.newUserId())
        newcomer.get("/Invites/$token").assertStatus(HttpStatusCode.NotFound)
        newcomer.postJson("/Invites/$token/Accept", "{}").assertStatus(HttpStatusCode.NotFound)

        // Others are not affected, and people can still say who they are, and are told the organisation is there
        other.admin.get("/t/${other.slug}").assertStatus(HttpStatusCode.OK)
        val me = member.get("/Me")
        me.assertStatus(HttpStatusCode.OK)
        assertTrue(me.text().contains(org.slug))

        assertEquals(bookingsBefore, count("Booking", org.tenantId))
        assertEquals(membersBefore, count("TenantMember", org.tenantId))
    }

    @Test
    fun `An organisation that is unsuspended is as it was`() = runBlocking {
        val org = factory.createOrg()
        val (member, _) = org.addMember()
        val hall = org.addFacility("Hall")
        val invite = org.admin.postJson("/t/${org.slug}/Invites", "{}").json()
        val token = invite.str("token")!!

        command().suspend(org.slug)
        member.get("/t/${org.slug}").assertStatus(HttpStatusCode.Forbidden)
        assertEquals(0, command().unsuspend(org.slug))

        member.get("/t/${org.slug}").assertStatus(HttpStatusCode.OK)
        org.admin.get("/t/${org.slug}/Settings").assertStatus(HttpStatusCode.OK)
        org.admin.postJson("/t/${org.slug}/Bookings", booking(hall)).assertStatus(HttpStatusCode.Created)
        factory.clientFor(ClerkFbsApiFactory.newUserId()).get("/Invites/$token").assertStatus(HttpStatusCode.OK)
    }

    private suspend fun statusOf(id: UUID): TenantStatus = factory.db.queryOne("SELECT Status FROM Tenant WHERE Id = ?", id) { it.intEnum<TenantStatus>("Status") }!!

    @Test
    fun `The commands say what happened in their exit codes and doing it twice changes nothing`() = runBlocking {
        val org = factory.createOrg()
        val command = command()

        assertEquals(0, command.suspend(org.slug))
        assertEquals(0, command.suspend(org.slug))
        assertEquals(TenantStatus.Suspended, statusOf(org.tenantId))
        assertEquals(0, command.unsuspend(org.slug))
        assertEquals(0, command.unsuspend(org.slug))
        assertEquals(TenantStatus.Active, statusOf(org.tenantId))

        assertEquals(1, command.suspend("no-such-org"))
        assertEquals(1, command.unsuspend("no-such-org"))

        // What each was, which the exit code doesn't say
        val suspensions = suspensions()
        assertEquals(SuspensionOutcome.Changed, suspensions.set(org.slug, true))
        assertEquals(SuspensionOutcome.AlreadyThatWay, suspensions.set(org.slug, true))
        assertEquals(SuspensionOutcome.Changed, suspensions.set(org.slug, false))
        assertEquals(SuspensionOutcome.AlreadyThatWay, suspensions.set(org.slug, false))
        assertEquals(SuspensionOutcome.NoSuchOrganization, suspensions.set("no-such-org", true))
    }

    @Test
    fun `The list says which organisations there are with how they are being used`() = runBlocking {
        val org = factory.createOrg(orgName = "Listed Org")
        val quiet = factory.createOrg()
        org.addMember()
        org.addMember(status = MemberStatus.Removed)
        val hall = org.addFacility("Hall")
        val now = Instant.now()
        factory.db.insert(
            Bookings,
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = hall,
                startUtc = now.plus(3, ChronoUnit.DAYS),
                endUtc = now.plus(3, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                conduct = "New",
                bookedByMemberId = UUID(0, 0),
                createdAt = now,
            ),
        )
        factory.db.insert(
            Bookings,
            Booking(
                id = UUID.randomUUID(),
                tenantId = org.tenantId,
                facilityId = hall,
                startUtc = now.plus(4, ChronoUnit.DAYS),
                endUtc = now.plus(4, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                conduct = "Old",
                bookedByMemberId = UUID(0, 0),
                createdAt = now.minus(3, ChronoUnit.DAYS),
            ),
        )
        command().suspend(quiet.slug)

        val list = suspensions().list()

        val listed = list.single { it.slug == org.slug }
        assertEquals("Listed Org", listed.name)
        assertEquals(TenantStatus.Active, listed.status)
        // The founder and one more: the person who was removed isn't counted
        assertEquals(2, listed.people)
        assertEquals(1, listed.bookingsInLastDay)
        assertEquals(TenantStatus.Suspended, list.single { it.slug == quiet.slug }.status)
        assertEquals(0, ListTenantsCommand(factory.db).list())
    }
}
