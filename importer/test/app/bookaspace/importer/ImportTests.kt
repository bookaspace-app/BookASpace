package app.bookaspace.importer

import app.bookaspace.accounts.Account
import app.bookaspace.audit.AuditEntry
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingCalendarEvent
import app.bookaspace.data.Repositories
import app.bookaspace.facilities.Facility
import app.bookaspace.json.AppJson
import app.bookaspace.legacy.LoginCode
import app.bookaspace.legacy.RosterEntry
import app.bookaspace.members.Invite
import app.bookaspace.members.Member
import app.bookaspace.members.MemberClaimToken
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.CalendarBookingPayload
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.telegram.TelegramLinkToken
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.CalendarConnectionStatus
import app.bookaspace.tenants.Team
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenants.TenantStatus
import app.bookaspace.testing.TestDatabase
import java.sql.DriverManager
import java.time.Instant
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

private fun at(text: String): Instant = Instant.parse(text)

class ImportTests {
    private class Result(val exitCode: Int, val output: String, val errors: String) {
        /** The numbers in the report's row for [entity]: fetched, created, updated, skipped, failed. */
        fun counts(entity: String): List<Int> {
            val line = Regex("(?m)^${Regex.escape(entity)} {2,}(\\d+) +(\\d+) +(\\d+) +(\\d+) +(\\d+)$").find(output)?.groupValues ?: error("No row for $entity in:\n$output\n$errors")
            return line.drop(1).map { it.toInt() }
        }
    }

    private fun environment(old: TestDatabase, new: TestDatabase): Map<String, String> = source(old) + target(new)

    private fun source(old: TestDatabase) =
        listOfNotNull("IMPORT_SOURCE_URL" to old.settings.url, old.settings.user?.let { "IMPORT_SOURCE_USER" to it }, old.settings.password?.let { "IMPORT_SOURCE_PASSWORD" to it }).toMap()

    private fun target(new: TestDatabase) =
        listOfNotNull("DATABASE_URL" to new.settings.url, new.settings.user?.let { "DATABASE_USER" to it }, new.settings.password?.let { "DATABASE_PASSWORD" to it }).toMap()

    private fun run(old: TestDatabase, new: TestDatabase, vararg arguments: String): Result {
        val out = mutableListOf<String>()
        val err = mutableListOf<String>()
        val exitCode = ImportCommand.run(arguments.toList(), environment(old, new), { out += it }, { err += it })
        return Result(exitCode, out.joinToString("\n"), err.joinToString("\n"))
    }

    /** The old database with everything in it, and a new one with the schema, and what the test does with them. */
    private fun withDatabases(test: suspend (old: TestDatabase, new: TestDatabase, repos: Repositories) -> Unit) = runBlocking {
        OldDatabaseFixture.create().use { old ->
            OldDatabaseFixture.fill(old)
            TestDatabase.create(withSchema = true).use { new -> test(old, new, Repositories(new.connect())) }
        }
    }

    @Test
    fun `Every table of the old database arrives in the new one with the same IDs`() = withDatabases { old, new, repos ->
        val result = run(old, new)

        assertEquals(2, result.exitCode, result.output)

        assertEquals(Account(id(2), "user_bob", "Bob Lim", "bob@example.com", at("2025-01-06T10:30:15Z"), at("2025-06-01T12:00:00Z")), repos.accounts.find(id(2)))
        assertEquals(Account(id(3), "user_carol", null, null, at("2025-02-01T00:00:00Z"), null), repos.accounts.find(id(3)))

        assertEquals(
            Tenant(id(12), "beta", "Beta Club", "Europe/London", "44", 15, TenantStatus.PendingDeletion, at("2026-03-01T00:00:00Z"), false, true, id(2), at("2025-01-11T09:00:00Z"), at("2025-01-11T09:00:00Z")),
            repos.tenants.find(id(12)),
        )
        assertEquals(TenantStatus.Active, repos.tenants.find(id(11))?.status)
        assertEquals(TenantStatus.Suspended, repos.tenants.find(id(13))?.status)
        assertNull(repos.tenants.find(id(14))?.createdByAccountId)

        assertEquals(listOf("Design team", "Operations"), repos.tenants.teams(id(11)).map { it.name })
        assertEquals(Team(id(21), id(11), "Design team", at("2025-01-10T08:30:00Z")), repos.tenants.findTeam(id(11), id(21)))
        assertNull(repos.tenants.findTeam(id(98), id(25)))

        assertEquals(
            Member(id(31), id(11), id(1), "Alice Tan", "6591234567", id(21), MemberRole.Admin, NotificationScope.All, MemberStatus.Active, null, at("2025-01-10T08:31:00Z"), at("2025-01-10T08:31:00Z")),
            repos.members.find(id(31)),
        )
        assertEquals(Triple(MemberRole.Member, NotificationScope.Team, MemberStatus.Pending), repos.members.find(id(32))?.let { Triple(it.role, it.notificationScope, it.status) })
        assertEquals(Triple(null, NotificationScope.None, MemberStatus.Unclaimed), repos.members.find(id(33))?.let { Triple(it.accountId, it.notificationScope, it.status) })
        assertEquals(Pair(MemberStatus.Removed, "555000111"), repos.members.find(id(34))?.let { it.status to it.legacyTelegramChatId })
        assertNull(repos.members.find(id(35))?.teamId)
        assertNull(repos.members.find(id(36))?.accountId)
        assertNull(repos.members.find(id(37)))

        assertEquals(Facility(id(42), id(11), "Studio", null, false, setOf(id(21), id(22)), at("2025-01-10T08:30:00Z"), at("2025-01-10T08:30:00Z")), repos.facilities.find(id(11), id(42)))
        assertEquals(Pair("Rooms", true), repos.facilities.find(id(11), id(41))?.let { it.category to it.isAvailableToAll })
        assertNull(repos.facilities.find(id(94), id(43)))

        assertEquals(
            Booking(
                id(61), id(11), id(41), at("2025-03-01T01:00:00Z"), at("2025-03-01T02:30:00Z"), "Weekly sync", "Bring the slides", "Sam Lee", "6591112222", id(31), null, null, id(21), id(71), 1,
                at("2025-02-20T09:15:30Z"), at("2025-02-20T09:15:30Z"), null,
            ),
            repos.bookings.find(id(11), id(61)),
        )
        assertEquals(
            Booking(
                id(62), id(11), id(41), at("2025-03-02T01:00:00Z"), at("2025-03-02T02:00:00Z"), "Workshop", null, null, null, id(32), id(31), id(31), id(22), id(71), 3,
                at("2025-02-20T09:15:30Z"), at("2025-02-21T11:00:00Z"), at("2025-02-21T11:00:00Z"),
            ),
            repos.bookings.find(id(11), id(62)),
        )
        assertNull(repos.bookings.find(id(11), id(64))?.updatedByMemberId)
        assertNull(repos.bookings.find(id(12), id(66))?.teamId)
        assertNull(repos.bookings.find(id(11), id(63)))
        assertNull(repos.bookings.find(id(11), id(65)))

        assertEquals(
            CalendarConnection(id(14), "delta@group.calendar.google.com", CalendarConnectionStatus.Pending, null, "abc123", at("2025-02-04T10:05:00Z"), at("2025-02-04T10:00:00Z")),
            repos.tenants.calendarConnection(id(14)),
        )
        assertEquals(CalendarConnectionStatus.Active, repos.tenants.calendarConnection(id(11))?.status)
        assertEquals(Pair(CalendarConnectionStatus.Failed, "Not shared with the service account"), repos.tenants.calendarConnection(id(12))?.let { it.status to it.lastError })
        assertEquals(CalendarConnectionStatus.Disabled, repos.tenants.calendarConnection(id(13))?.status)
        assertNull(repos.tenants.calendarConnection(id(87)))
        assertEquals(BookingCalendarEvent(id(61), "acme@group.calendar.google.com", "evt61", 1, at("2025-02-20T09:16:00Z")), repos.bookings.calendarEvent(id(61)))
        assertNull(repos.bookings.calendarEvent(id(86)))

        assertEquals(Invite(id(101), id(11), "hash-invite-1", MemberRole.Admin, id(21), at("2025-04-01T00:00:00Z"), 5, 1, null, id(31), at("2025-03-01T00:00:00Z")), repos.members.findInvite(id(11), id(101)))
        assertEquals(at("2025-03-05T12:00:00Z"), repos.members.findInvite(id(11), id(102))?.revokedAt)
        assertNull(repos.members.findInvite(id(11), id(103))?.createdByMemberId)
        assertNull(repos.members.findInvite(id(11), id(104)))
        assertEquals(MemberClaimToken(id(111), id(1), id(11), "hash-claim-1", at("2025-03-10T10:00:00.500Z"), null), repos.members.findClaimToken(id(111)))
        assertEquals(at("2025-03-11T09:00:00Z"), repos.members.findClaimToken(id(112))?.usedAt)
        assertNull(repos.members.findClaimToken(id(113)))

        assertEquals(TelegramLink(id(1), "123456789", at("2025-02-10T12:00:00Z")), repos.telegram.findByAccount(id(1)))
        assertNull(repos.telegram.findTokenByAccount(id(1)))
        assertNull(repos.telegram.findByAccount(id(2)))
        assertEquals(TelegramLinkToken(id(2), "hash-tg-2", at("2025-02-11T12:10:00.250Z")), repos.telegram.findTokenByAccount(id(2)))
        assertEquals(TelegramLink(id(3), "-100200300", at("2025-02-12T12:00:00Z")), repos.telegram.findByAccount(id(3)))
        assertEquals(TelegramLinkToken(id(3), "hash-tg-3", at("2025-02-12T12:10:00Z")), repos.telegram.findTokenByAccount(id(3)))
        assertNull(repos.telegram.findByAccount(id(4)))
        assertNull(repos.telegram.findTokenByAccount(id(4)))
        assertEquals(TelegramLink(id(5), "555666777", at("2025-02-03T08:00:00Z")), repos.telegram.findByAccount(id(5)))
        assertNull(repos.telegram.findByAccount(id(77)))

        assertEquals(RosterEntry(id(131), id(11), "Cara Lee", "Design team", "6595550001"), repos.phoneSignIn.findRosterEntry(id(131)))
        assertNull(repos.phoneSignIn.findRosterEntry(id(132))?.teamName)
        assertNull(repos.phoneSignIn.findRosterEntry(id(133)))
        assertEquals(LoginCode("6591234567", "hash-otp-1", at("2025-03-01T08:00:00Z")), repos.phoneSignIn.findLoginCode("6591234567"))

        assertEquals(
            AuditEntry(id(161), id(11), id(31), "booking.created", "Booking", id(61), "Booked Main Hall", at("2025-02-20T09:15:30.123456Z")),
            repos.audit.find(id(161)),
        )
        assertNull(repos.audit.find(id(162))?.actorMemberId)
        assertNull(repos.audit.find(id(163))?.targetId)
        assertNull(repos.audit.find(id(164)))
    }

    @Test
    fun `The outbox gets the messages that are not done, with their payloads in the new shape and no lease`() = withDatabases { old, new, repos ->
        run(old, new)

        val created = repos.outbox.find(id(151))!!
        assertEquals(OutboxStatus.Pending, created.status)
        assertEquals(at("2025-03-01T00:00:00.000100Z"), created.nextAttemptAt)
        val createdPayload = AppJson.decodeFromString<TelegramBookingPayload>(created.payloadText)
        assertEquals(BookingChange.Created, createdPayload.change)
        assertEquals(listOf(id(61)), createdPayload.bookingIds)
        assertEquals(id(31), createdPayload.actorMemberId)
        assertNull(createdPayload.previousStartUtc)

        val calendar = repos.outbox.find(id(152))!!
        assertEquals(Pair(2, "Google said no"), calendar.attempts to calendar.lastError)
        assertEquals(CalendarBookingPayload(id(61), true).let { it.bookingId to it.force }, AppJson.decodeFromString<CalendarBookingPayload>(calendar.payloadText).let { it.bookingId to it.force })

        val leased = repos.outbox.find(id(155))!!
        assertEquals(Pair(null, null), leased.lockedUntil to leased.lockedBy)
        assertEquals(1, leased.attempts)
        val leasedPayload = AppJson.decodeFromString<TelegramBookingPayload>(leased.payloadText)
        assertEquals(BookingChange.Cancelled, leasedPayload.change)
        assertEquals(listOf(id(62), id(61)), leasedPayload.bookingIds)
        assertEquals(at("2025-03-02T01:00:00Z"), leasedPayload.previousStartUtc)
        assertEquals(listOf(id(31)), leasedPayload.delivered)

        assertEquals("""{"Anything":1}""", repos.outbox.find(id(157))?.payloadText)
        assertNull(repos.outbox.find(id(153)))
        assertNull(repos.outbox.find(id(154)))
        assertNull(repos.outbox.find(id(156)))
    }

    @Test
    fun `The report counts every row, and says which could not be imported and why`() = withDatabases { old, new, _ ->
        val result = run(old, new)

        // fetched, created, updated, skipped, failed
        assertEquals(listOf(5, 5, 0, 0, 0), result.counts("accounts"))
        assertEquals(listOf(4, 4, 0, 0, 0), result.counts("tenants"))
        assertEquals(listOf(4, 3, 0, 0, 1), result.counts("teams"))
        assertEquals(listOf(8, 7, 0, 0, 1), result.counts("members"))
        assertEquals(listOf(4, 3, 0, 0, 1), result.counts("facilities"))
        assertEquals(listOf(4, 2, 0, 0, 2), result.counts("facility_teams"))
        assertEquals(listOf(6, 4, 0, 0, 2), result.counts("bookings"))
        assertEquals(listOf(5, 4, 0, 0, 1), result.counts("calendar_connections"))
        assertEquals(listOf(2, 1, 0, 0, 1), result.counts("booking_calendar_events"))
        assertEquals(listOf(4, 3, 0, 0, 1), result.counts("invites"))
        assertEquals(listOf(3, 2, 0, 0, 1), result.counts("member_claim_tokens"))
        assertEquals(listOf(4, 3, 0, 0, 1), result.counts("telegram_links"))
        assertEquals(listOf(2, 2, 0, 0, 0), result.counts("telegram_link_tokens"))
        assertEquals(listOf(3, 2, 0, 0, 1), result.counts("roster_entries"))
        assertEquals(listOf(2, 2, 0, 0, 0), result.counts("login_codes"))
        assertEquals(listOf(7, 4, 0, 2, 1), result.counts("outbox_messages"))
        assertEquals(listOf(4, 3, 0, 0, 1), result.counts("audit_entries"))

        assertContains(result.output, "bookings ${id(63)}: its member ${id(91)} is not in the old database")
        assertContains(result.output, "bookings ${id(65)}: its facility ${id(89)} is not in the old database")
        assertContains(result.output, "facility_teams ${id(42)}/${id(93)}: its unit ${id(93)} is not in the old database")
        assertContains(result.output, "teams ${id(25)}: its organisation ${id(98)} is not in the old database")
        assertContains(result.output, "Booking.UnitId: its unit is not in the old database, set to none: 1 (for example ${id(66)})")
        assertContains(result.output, "Tenant.CreatedByUserId: its account is not in the old database, set to none: 1 (for example ${id(14)})")
        assertContains(result.output, "TelegramLink rows with neither a chat nor a token, not carried over: 1 (for example ${id(4)})")
        assertContains(result.output, "TelegramLink.LinkedAt is empty, the time the account was made is used: 1 (for example ${id(5)})")
        assertContains(result.output, "AuditEntry.TargetId is not an ID, set to none: 1 (for example ${id(163)})")
        assertContains(result.output, "1 OutboxMessage rows are Done: history")
        assertContains(result.output, "OutboxMessage of a type that this importer does not know, the payload is kept as it was: 1 (for example ${id(157)})")
        assertEquals("", result.errors)
    }

    @Test
    fun `Running again changes nothing and adds nothing twice`() = withDatabases { old, new, repos ->
        run(old, new)

        val again = run(old, new)

        assertEquals(2, again.exitCode)
        assertEquals(listOf(5, 0, 0, 5, 0), again.counts("accounts"))
        assertEquals(listOf(8, 0, 0, 7, 1), again.counts("members"))
        assertEquals(listOf(4, 0, 0, 2, 2), again.counts("facility_teams"))
        assertEquals(listOf(6, 0, 0, 4, 2), again.counts("bookings"))
        assertEquals(listOf(3, 0, 0, 2, 1), again.counts("roster_entries"))
        assertEquals(listOf(7, 0, 0, 6, 1), again.counts("outbox_messages"))
        assertEquals(listOf(4, 0, 0, 3, 1), again.counts("audit_entries"))
        assertEquals(4, repos.tenants.all().size)
    }

    @Test
    fun `A row that changed in the old database is updated, and only that one`() = withDatabases { old, new, repos ->
        run(old, new)
        OldDatabaseFixture.execute(old, "UPDATE Booking SET Conduct = 'Weekly sync, moved', Revision = 2 WHERE Id = '${id(61)}'")

        val again = run(old, new)

        assertEquals(listOf(6, 0, 1, 3, 2), again.counts("bookings"))
        assertEquals(listOf(4, 0, 0, 4, 0), again.counts("tenants"))
        assertEquals(Pair("Weekly sync, moved", 2), repos.bookings.find(id(11), id(61))?.let { it.title to it.revision })
    }

    @Test
    fun `A booking title longer than the new schema holds is cut and reported`() = withDatabases { old, new, repos ->
        OldDatabaseFixture.execute(old, "UPDATE Booking SET Conduct = REPEAT('x', 150) WHERE Id = '${id(61)}'")

        val result = run(old, new)

        assertEquals("x".repeat(100), repos.bookings.find(id(11), id(61))?.title)
        assertContains(result.output, "Booking titles longer than 100 characters were cut: 1 (for example ${id(61)})")
    }

    @Test
    fun `A message that was carried over and has been done since is brought up to date, not left to be sent twice`() = withDatabases { old, new, repos ->
        run(old, new)
        OldDatabaseFixture.execute(old, "UPDATE OutboxMessage SET Status = 2, CompletedAt = '2025-03-05 10:00:00' WHERE Id = '${id(151)}'")

        val again = run(old, new)

        assertEquals(listOf(7, 0, 1, 5, 1), again.counts("outbox_messages"))
        assertEquals(Pair(OutboxStatus.Done, at("2025-03-05T10:00:00Z")), repos.outbox.find(id(151))?.let { it.status to it.completedAt })
    }

    @Test
    fun `A dry run reads and compares and writes nothing, and reports what a run would do`() = withDatabases { old, new, repos ->
        val dry = run(old, new, "--dry-run")

        assertEquals(2, dry.exitCode)
        assertEquals(emptyList(), repos.tenants.all())
        assertNull(repos.accounts.find(id(1)))
        assertEquals(listOf(6, 4, 0, 0, 2), dry.counts("bookings"))
        assertEquals(listOf(4, 2, 0, 0, 2), dry.counts("facility_teams"))
        assertEquals(listOf(7, 4, 0, 2, 1), dry.counts("outbox_messages"))
        assertContains(dry.output, "Dry run (nothing was written)")

        run(old, new)
        val after = run(old, new, "--dry-run")
        assertEquals(listOf(6, 0, 0, 4, 2), after.counts("bookings"))
    }

    @Test
    fun `The old database is never written to`() = withDatabases { old, new, _ ->
        val tables =
            mapOf(
                "UserAccount" to "Id, ClerkUserId, Name", "Tenant" to "Id, Name, Status", "Unit" to "Id, Name", "TenantMember" to "Id, DisplayName, Status", "Facility" to "Id, Name",
                "FacilityUnitAccess" to "Id, UnitId", "Booking" to "Id, Conduct, Revision, UpdatedAt", "BookingCalendarEvent" to "BookingId, EventId", "CalendarConnection" to "Id, Status",
                "TenantInvite" to "Id, Uses", "MemberClaimToken" to "Id, UsedAt", "TelegramLink" to "Id, ChatId, TokenHash", "RosterEntry" to "Id, Name", "LoginOtp" to "Id, CodeHash",
                "OutboxMessage" to "Id, Status, Attempts, LockedBy", "AuditEntry" to "Id, Summary",
            )

        fun fingerprint(): List<String> =
            DriverManager.getConnection(old.settings.url, old.settings.user, old.settings.password).use { connection ->
                tables.map { (table, columns) ->
                    connection.createStatement().use { s ->
                        s.executeQuery("SELECT COUNT(*), COALESCE(SUM(CRC32(CONCAT_WS('|', $columns))), 0) FROM `$table`").use { r ->
                            r.next()
                            "$table ${r.getLong(1)} ${r.getLong(2)}"
                        }
                    }
                }
            }

        val before = fingerprint()

        run(old, new)
        run(old, new, "--dry-run")

        assertEquals(before, fingerprint())
        OldDatabase(old.settings).use { source ->
            // The test server is TiDB, which cannot enforce a read-only transaction (see OldDatabase), so what is checked is that the importer has no way to send a write
            assertFailsWith<IllegalArgumentException> { source.rows("DELETE FROM Booking") }
            assertFailsWith<IllegalArgumentException> { source.rows("UPDATE Tenant SET Name = 'x'") }
            assertEquals(false, source.serverEnforcesReadOnly)
        }
        assertEquals(before, fingerprint())
    }

    @Test
    fun `A row the new database refuses is reported and the rest are imported`() = runBlocking {
        OldDatabaseFixture.create().use { old ->
            OldDatabaseFixture.execute(
                old,
                "ALTER TABLE Unit MODIFY Name varchar(300) NOT NULL",
                "INSERT INTO Tenant (Id, Slug, Name, TimeZone, DefaultCountryCode, SlotMinutes, Status, DeleteAfter, RequireApproval, LegacyClaimEnabled, CreatedByUserId, CreatedAt) VALUES ('${id(11)}', 'acme', 'Acme Studio', 'Asia/Singapore', '65', 30, 1, NULL, 1, 0, NULL, '2025-01-10 08:30:00')",
                "INSERT INTO Unit (Id, TenantId, Name) VALUES ('${id(21)}', '${id(11)}', 'One'), ('${id(22)}', '${id(11)}', 'Two'), ('${id(23)}', '${id(11)}', '${"x".repeat(150)}'), ('${id(24)}', '${id(11)}', 'Four'), ('${id(25)}', '${id(11)}', 'Five')",
            )
            TestDatabase.create(withSchema = true).use { new ->
                val repos = Repositories(new.connect())

                val result = run(old, new)

                assertEquals(2, result.exitCode)
                assertEquals(listOf(5, 4, 0, 0, 1), result.counts("teams"))
                assertContains(result.output, "teams ${id(23)}: a value does not fit its column in the new schema")
                assertFalse(result.output.contains("xxxxx"))
                assertEquals(listOf("Five", "Four", "One", "Two"), repos.tenants.teams(id(11)).map { it.name })
            }
        }
    }

    @Test
    fun `A row the database itself refuses is found among the many that were sent with it`() = runBlocking {
        OldDatabaseFixture.create().use { old ->
            OldDatabaseFixture.execute(old, "ALTER TABLE UserAccount DROP INDEX UX_UserAccount_ClerkUserId", accounts(1..40), "UPDATE UserAccount SET ClerkUserId = 'user_7' WHERE Id = '${id(30)}'")
            TestDatabase.create(withSchema = true).use { new ->
                val repos = Repositories(new.connect())

                val result = run(old, new)

                assertEquals(listOf(40, 39, 0, 0, 1), result.counts("accounts"))
                assertContains(result.output, "accounts ${id(30)}: a value that has to be unique is used by another row")
                assertContains(result.output, "Trying the 40 rows again in halves")
                assertEquals((1..40).map(::id).toSet() - id(30), repos.accounts.findAll((1..40).map(::id)).map { it.id }.toSet())
            }
        }
    }

    @Test
    fun `A new row can have the name that a row in the same chunk gave up`() = withDatabases { old, new, repos ->
        run(old, new)
        // 20 comes before 21 in the old table, so it is read first
        OldDatabaseFixture.execute(old, "UPDATE Unit SET Name = 'Renamed' WHERE Id = '${id(21)}'", "INSERT INTO Unit (Id, TenantId, Name) VALUES ('${id(20)}', '${id(11)}', 'Design team')")

        val again = run(old, new)

        assertEquals(listOf(5, 1, 1, 2, 1), again.counts("teams"))
        assertEquals(listOf("Design team", "Operations", "Renamed"), repos.tenants.teams(id(11)).map { it.name })
    }

    @Test
    fun `The number of statements sent does not grow with the number of rows in a chunk`() = runBlocking {
        suspend fun statementsFor(rows: Int): List<Int> =
            OldDatabaseFixture.create().use { old ->
                OldDatabaseFixture.execute(old, accounts(1..rows))
                TestDatabase.create(withSchema = true).use { new ->
                    val url = new.settings.url.let { it + (if ('?' in it) "&" else "?") + "queryInterceptors=${CountingInterceptor::class.java.name}" }
                    listOf("first", "again").map {
                        CountingInterceptor.accountStatements.set(0)
                        assertEquals(0, ImportCommand.run(emptyList(), environment(old, new) + ("DATABASE_URL" to url), {}, {}))
                        CountingInterceptor.accountStatements.get()
                    }
                }
            }

        // The first run looks the rows up and adds them, and the second only looks them up
        assertEquals(listOf(2, 1), statementsFor(5))
        assertEquals(listOf(2, 1), statementsFor(500))
    }

    @Test
    fun `The progress says what is read, how far each table is, and how long it took`() = withDatabases { old, new, _ ->
        val output = run(old, new).output

        assertContains(output, Regex("""(?m)^\[ *\d+\.\ds] Reading Booking from the old database$"""))
        assertContains(output, Regex("""(?m)^\[ *\d+\.\ds]   read 6 rows of Booking in \S+$"""))
        assertContains(output, Regex("""bookings: 6 of 6 \(100%\), 4 created, 0 updated, 0 skipped, 2 failed; looked up in \S+, written in \S+"""))
        assertContains(output, Regex("""bookings done in \S+: 4 created, 0 updated, 0 skipped, 2 failed"""))
    }

    private fun accounts(ids: IntRange) =
        "INSERT INTO UserAccount (Id, ClerkUserId, Name, Email, CreatedAt, DeletedAt) VALUES " + ids.joinToString { "('${id(it)}', 'user_$it', 'Person $it', NULL, '2025-01-05 09:00:00', NULL)" }

    @Test
    fun `With nothing wrong the exit code is 0`() = runBlocking {
        OldDatabaseFixture.create().use { old ->
            OldDatabaseFixture.execute(
                old,
                "INSERT INTO Tenant (Id, Slug, Name, TimeZone, DefaultCountryCode, SlotMinutes, Status, DeleteAfter, RequireApproval, LegacyClaimEnabled, CreatedByUserId, CreatedAt) VALUES ('${id(11)}', 'acme', 'Acme Studio', 'Asia/Singapore', '65', 30, 1, NULL, 1, 0, NULL, '2025-01-10 08:30:00')",
            )
            TestDatabase.create(withSchema = true).use { new ->
                val result = run(old, new)

                assertEquals(0, result.exitCode, result.output)
                assertEquals(listOf(1, 1, 0, 0, 0), result.counts("tenants"))
            }
        }
    }

    @Test
    fun `The time zone of the machine changes nothing that is stored`() = withDatabases { old, new, repos ->
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            run(old, new)
        } finally {
            TimeZone.setDefault(before)
        }

        assertEquals(at("2025-03-01T01:00:00Z"), repos.bookings.find(id(11), id(61))?.startsAt)
        assertEquals(at("2025-03-10T10:00:00.500Z"), repos.members.findClaimToken(id(111))?.expiresAt)
    }

    @Test
    fun `A new database that has not been migrated is refused`() = runBlocking {
        OldDatabaseFixture.create().use { old ->
            TestDatabase.create().use { empty ->
                val result = run(old, empty)

                assertEquals(1, result.exitCode)
                assertContains(result.errors, "migrator apply")
            }
        }
    }

    @Test
    fun `A source that is not the old database stops the run`() = runBlocking {
        TestDatabase.create().use { notOld ->
            TestDatabase.create(withSchema = true).use { new ->
                val result = run(notOld, new)

                assertEquals(1, result.exitCode)
                assertContains(result.errors, "Is it the old BookASpace database?")
            }
        }
    }

    @Test
    fun `Wrong arguments are 64, and no password is printed`() = runBlocking {
        TestDatabase.create(withSchema = true).use { new ->
            val target = target(new)
            val sourceOnly = mapOf("IMPORT_SOURCE_URL" to new.settings.url)

            val noSource = ImportCommand.run(emptyList(), target, {}, {})
            val sameDatabase = mutableListOf<String>()
            val same = ImportCommand.run(emptyList(), target + sourceOnly, {}, { sameDatabase += it })
            val noTarget = ImportCommand.run(emptyList(), sourceOnly, {}, {})
            val broken = mutableListOf<String>()
            val unreadable = ImportCommand.run(emptyList(), target + mapOf("IMPORT_SOURCE_URL" to "mysql://hunter2", "IMPORT_SOURCE_PASSWORD" to "hunter2"), {}, { broken += it })
            val unknown = ImportCommand.run(listOf("--nonsense"), target + sourceOnly, {}, {})

            assertEquals(listOf(64, 64, 64, 64, 64), listOf(noSource, same, noTarget, unreadable, unknown))
            assertContains(sameDatabase.joinToString(), "same one")
            assertFalse(broken.joinToString().contains("hunter2"))
        }
    }

    @Test
    fun `A password is never printed, not even when the connection fails`() = runBlocking {
        OldDatabaseFixture.create().use { old ->
            TestDatabase.create(withSchema = true).use { new ->
                val out = mutableListOf<String>()
                val env = target(new) + mapOf("IMPORT_SOURCE_URL" to old.settings.url, "IMPORT_SOURCE_USER" to "nobody", "IMPORT_SOURCE_PASSWORD" to "hunter2-secret")

                val exit = ImportCommand.run(emptyList(), env, { out += it }, { out += it })

                assertEquals(1, exit)
                assertFalse(out.joinToString().contains("hunter2-secret"))
            }
        }
    }

    @Test
    fun `The source can be given as arguments instead of variables`() = runBlocking {
        OldDatabaseFixture.create().use { old ->
            TestDatabase.create(withSchema = true).use { new ->
                val exit = ImportCommand.run(listOf("--source-url", old.settings.url, "--dry-run") + listOfNotNull(old.settings.user?.let { "--source-user=$it" }), target(new), {}, {})

                assertEquals(0, exit)
            }
        }
    }
}
