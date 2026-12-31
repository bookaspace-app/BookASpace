package app.bookaspace.data

import app.bookaspace.accounts.Account
import app.bookaspace.audit.AuditEntry
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingCalendarEvent
import app.bookaspace.facilities.Facility
import app.bookaspace.members.Invite
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.Team
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.testing.TestDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What goes in through a repository comes out through it, and what the schema promises about deleting and about time. */
class RepositoryTests {
    private val at = Instant.parse("2026-05-06T07:08:09.123456Z")

    private suspend fun withRepositories(block: suspend (Repositories) -> Unit) {
        TestDatabase.create(withSchema = true).use { database -> database.connect().use { block(Repositories(it)) } }
    }

    private class Org(val account: Account, val tenant: Tenant, val team: Team, val member: Member, val facility: Facility)

    private suspend fun Repositories.org(): Org {
        val account = Account(UUID.randomUUID(), "user_${UUID.randomUUID()}", "Sam Lee", "sam@example.com", at)
        accounts.insert(account)
        val tenant = Tenant(UUID.randomUUID(), "t-${UUID.randomUUID().toString().take(8)}", "Acme Studio", createdByAccountId = account.id, createdAt = at)
        tenants.insert(tenant)
        val team = Team(UUID.randomUUID(), tenant.id, "Design", at)
        tenants.insertTeam(team)
        val member = Member(UUID.randomUUID(), tenant.id, account.id, "Sam Lee", "6591234567", team.id, MemberRole.Admin, NotificationScope.Team, MemberStatus.Active, "42", at, at)
        members.insert(member)
        val facility = Facility(UUID.randomUUID(), tenant.id, "Studio", "Rooms", false, setOf(team.id), at, at)
        facilities.insert(facility)
        return Org(account, tenant, team, member, facility)
    }

    private fun Org.booking(start: String, end: String, id: UUID = UUID.randomUUID()) = Booking(id, tenant.id, facility.id, Instant.parse(start), Instant.parse(end), "Workshop", "Bring a laptop", "Pat", "6598765432", member.id, null, null, team.id, null, 1, at, at)

    @Test
    fun `An organisation with its people, facilities and bookings comes back as it went in`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val booking = org.booking("2026-06-01T01:00:00Z", "2026-06-01T02:00:00Z")
            repos.bookings.insert(booking)
            repos.bookings.saveCalendarEvent(BookingCalendarEvent(booking.id, "cal", "evt", 1, at))

            assertEquals(org.account, repos.accounts.findByClerkUserId(org.account.clerkUserId))
            assertEquals(org.tenant, repos.tenants.findBySlug(org.tenant.slug))
            assertEquals(listOf(org.team), repos.tenants.teams(org.tenant.id))
            assertEquals(org.member, repos.members.findByAccount(org.tenant.id, org.account.id))
            assertEquals(org.facility, repos.facilities.find(org.tenant.id, org.facility.id))
            assertEquals(booking, repos.bookings.find(org.tenant.id, booking.id))
            assertEquals(BookingCalendarEvent(booking.id, "cal", "evt", 1, at), repos.bookings.calendarEvent(booking.id))
        }
    }

    @Test
    fun `A slug is looked up exactly as it is written`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            assertNull(repos.tenants.findBySlug(org.tenant.slug.uppercase()))
        }
    }

    @Test
    fun `Saving a row that is there changes it and saving one that is not adds it, with the ID it has`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val preserved = UUID.fromString("00000000-0000-4000-8000-000000000001")

            repos.tenants.save(org.tenant.copy(name = "Renamed"))
            repos.accounts.save(Account(preserved, "user_imported", "Imported", null, at))
            repos.accounts.save(Account(preserved, "user_imported", "Imported again", null, at))
            repos.facilities.save(org.facility.copy(name = "Renamed", teamIds = emptySet()))

            assertEquals("Renamed", repos.tenants.find(org.tenant.id)!!.name)
            assertEquals("Imported again", repos.accounts.find(preserved)!!.name)
            assertEquals(Facility(org.facility.id, org.tenant.id, "Renamed", "Rooms", false, emptySet(), at, at), repos.facilities.find(org.tenant.id, org.facility.id))
        }
    }

    @Test
    fun `Saving a row whose ID is new but whose slug is taken is refused and leaves the row that has the slug alone`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()

            val failure = assertFailsWith<Exception> { repos.tenants.save(org.tenant.copy(id = UUID.randomUUID(), name = "Impostor")) }

            assertTrue(failure.isDuplicate())
            assertEquals(org.tenant, repos.tenants.findBySlug(org.tenant.slug))
        }
    }

    @Test
    fun `A second row with the same unique value is refused as a duplicate`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()

            val sameClerkUser = assertFailsWith<Exception> { repos.accounts.insert(org.account.copy(id = UUID.randomUUID())) }
            val sameSlug = assertFailsWith<Exception> { repos.tenants.insert(org.tenant.copy(id = UUID.randomUUID())) }
            val sameTeam = assertFailsWith<Exception> { repos.tenants.insertTeam(Team(UUID.randomUUID(), org.tenant.id, "Design", at)) }
            val samePhone = assertFailsWith<Exception> { repos.members.insert(org.member.copy(id = UUID.randomUUID(), accountId = null)) }

            assertTrue(listOf(sameClerkUser, sameSlug, sameTeam, samePhone).all { it.isDuplicate() })
        }
    }

    @Test
    fun `Deleting an organisation deletes everything that is its own`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val booking = org.booking("2026-06-01T01:00:00Z", "2026-06-01T02:00:00Z")
            repos.bookings.insert(booking)
            repos.members.insertInvite(Invite(UUID.randomUUID(), org.tenant.id, "hash", teamId = org.team.id, expiresAt = at, maxUses = 1, createdByMemberId = org.member.id, createdAt = at))
            repos.audit.add(AuditEntry(UUID.randomUUID(), org.tenant.id, org.member.id, "x", null, null, "Did x", at))
            repos.outbox.add(OutboxMessage(UUID.randomUUID(), org.tenant.id, "t", buildJsonObject { put("a", 1) }, createdAt = at))
            repos.tenants.saveCalendarConnection(CalendarConnection(org.tenant.id, "cal", createdAt = at))

            repos.tenants.delete(org.tenant.id)

            assertNull(repos.tenants.find(org.tenant.id))
            assertNull(repos.bookings.find(org.tenant.id, booking.id))
            assertNull(repos.members.find(org.member.id))
            assertEquals(emptyList(), repos.tenants.teams(org.tenant.id))
            assertEquals(emptyList(), repos.members.invites(org.tenant.id))
            assertEquals(emptyList(), repos.audit.recent(org.tenant.id, 10))
            assertEquals(emptyList(), repos.outbox.forTenant(org.tenant.id))
            assertNull(repos.tenants.calendarConnection(org.tenant.id))
            // The account that made it is still there
            assertNotNull(repos.accounts.find(org.account.id))
        }
    }

    @Test
    fun `A facility with bookings, and a member who made one, cannot be deleted`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            repos.bookings.insert(org.booking("2026-06-01T01:00:00Z", "2026-06-01T02:00:00Z"))

            assertFailsWith<Exception> { repos.facilities.delete(org.tenant.id, org.facility.id) }
            assertFailsWith<Exception> { repos.members.delete(org.tenant.id, org.member.id) }
        }
    }

    @Test
    fun `Deleting a team leaves its members, bookings and invites without one`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val booking = org.booking("2026-06-01T01:00:00Z", "2026-06-01T02:00:00Z")
            repos.bookings.insert(booking)

            assertTrue(repos.tenants.deleteTeam(org.tenant.id, org.team.id))

            assertNull(repos.members.find(org.member.id)!!.teamId)
            assertNull(repos.bookings.find(org.tenant.id, booking.id)!!.teamId)
            assertEquals(emptySet(), repos.facilities.find(org.tenant.id, org.facility.id)!!.teamIds)
        }
    }

    @Test
    fun `Bookings that take any of the time are found, and ones that only touch or were cancelled are not`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val before = org.booking("2026-06-01T00:00:00Z", "2026-06-01T01:00:00Z")
            val inside = org.booking("2026-06-01T01:30:00Z", "2026-06-01T02:30:00Z")
            val after = org.booking("2026-06-01T03:00:00Z", "2026-06-01T04:00:00Z")
            val cancelled = org.booking("2026-06-01T01:00:00Z", "2026-06-01T03:00:00Z").cancel(org.member.id, at)
            listOf(before, inside, after, cancelled).forEach { repos.bookings.insert(it) }

            val found = repos.bookings.overlapping(org.tenant.id, org.facility.id, Instant.parse("2026-06-01T01:00:00Z"), Instant.parse("2026-06-01T03:00:00Z"))

            assertEquals(listOf(inside.id), found.map { it.id })
            assertTrue(inside.overlaps(org.facility.id, Instant.parse("2026-06-01T01:00:00Z"), Instant.parse("2026-06-01T03:00:00Z")))
            assertFalse(before.overlaps(org.facility.id, Instant.parse("2026-06-01T01:00:00Z"), Instant.parse("2026-06-01T03:00:00Z")))
            assertEquals(2, cancelled.revision)
        }
    }

    @Test
    fun `Locking facilities returns them in the same order whatever order they are asked for`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val second = org.facility.copy(id = UUID.randomUUID(), name = "Second")
            repos.facilities.insert(second)

            val ids = listOf(org.facility.id, second.id)
            val one = repos.db.transaction { repos.facilities.lock(org.tenant.id, ids).map { it.id } }
            val other = repos.db.transaction { repos.facilities.lock(org.tenant.id, ids.reversed()).map { it.id } }

            assertEquals(ids.toSet(), one.toSet())
            assertEquals(one, other)
        }
    }

    @Test
    fun `One transaction joins several repositories, and rolls them all back`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val extra = org.facility.copy(id = UUID.randomUUID(), name = "Extra")

            assertFailsWith<IllegalStateException> {
                repos.db.transaction {
                    repos.facilities.insert(extra)
                    repos.audit.add(AuditEntry(UUID.randomUUID(), org.tenant.id, null, "x", null, null, "Did x", at))
                    error("Fails")
                }
            }

            assertNull(repos.facilities.find(org.tenant.id, extra.id))
            assertEquals(emptyList(), repos.audit.recent(org.tenant.id, 10))
        }
    }

    @Test
    fun `Times keep their microseconds and do not move with the time zone of the machine`() = runBlocking {
        val zone = TimeZone.getDefault()
        try {
            withRepositories { repos ->
                val org = repos.org()
                TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
                val booking = org.booking("2026-03-08T06:30:00.123456Z", "2026-03-08T07:30:00Z")
                repos.bookings.insert(booking)
                TimeZone.setDefault(TimeZone.getTimeZone("Asia/Singapore"))

                val stored = repos.bookings.find(org.tenant.id, booking.id)!!
                assertEquals(Instant.parse("2026-03-08T06:30:00.123456Z"), stored.startsAt)
                assertEquals(at, stored.createdAt)
                val raw = repos.db.transaction {
                    exec("SELECT CAST(starts_at AS CHAR) FROM bookings WHERE tenant_id = X'${org.tenant.id.toString().replace("-", "")}'") {
                        it.next()
                        it.getString(1)
                    }
                }
                assertEquals("2026-03-08 06:30:00.123456", raw)
            }
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    @Test
    fun `The outbox hands a message to one dispatcher at a time and keeps what it was given`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val message = OutboxMessage(UUID.randomUUID(), org.tenant.id, "test", buildJsonObject { put("bookingId", "b1") }, nextAttemptAt = at, createdAt = at)
            repos.outbox.add(message)
            val first = UUID.randomUUID()
            val second = UUID.randomUUID()
            val now = at.plusSeconds(1)

            val taken = repos.outbox.claim(first, now, now.plus(Duration.ofMinutes(2)), 8, 10)
            val takenAgain = repos.outbox.claim(second, now, now.plus(Duration.ofMinutes(2)), 8, 10)

            assertEquals(listOf(message.id), taken.map { it.id })
            assertEquals("""{"bookingId":"b1"}""", taken.single().payloadText)
            assertEquals(1, taken.single().attempts)
            assertEquals(emptyList(), takenAgain)
            assertFalse(repos.outbox.complete(message.id, second, now))
            assertTrue(repos.outbox.complete(message.id, first, now))
            assertEquals(OutboxStatus.Done, repos.outbox.find(message.id)!!.status)
        }
    }

    @Test
    fun `Messages of an organisation that is suspended are not handed out`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            repos.tenants.save(org.tenant.copy(status = TenantStatus.Suspended))
            repos.outbox.add(OutboxMessage(UUID.randomUUID(), org.tenant.id, "test", buildJsonObject { }, nextAttemptAt = at, createdAt = at))

            assertEquals(emptyList(), repos.outbox.claim(UUID.randomUUID(), at.plusSeconds(1), at.plusSeconds(60), 8, 10))
            assertEquals(1, repos.outbox.heldCount())
        }
    }

    @Test
    fun `An account links one chat and a chat links one account`() = runBlocking {
        withRepositories { repos ->
            val org = repos.org()
            val other = Account(UUID.randomUUID(), "user_other", null, null, at)
            repos.accounts.insert(other)

            repos.telegram.save(TelegramLink(org.account.id, "777", at))

            assertEquals("777", repos.telegram.findByAccount(org.account.id)!!.chatId)
            assertTrue(assertFailsWith<Exception> { repos.telegram.save(TelegramLink(other.id, "777", at)) }.isDuplicate())
        }
    }
}
