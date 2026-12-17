package app.bookaspace.importer

import app.bookaspace.testing.TestDatabase
import java.sql.DriverManager
import java.util.UUID

/** An id for a row in the fixture: `id(7)` is `00000000-0000-0000-0000-000000000007`, so the tests can say which row they mean. */
fun id(n: Int): UUID = UUID.fromString("00000000-0000-0000-0000-%012d".format(n))

private fun q(n: Int) = "'${id(n)}'"

/** The database of the .NET version: made from `reference-schema.sql` on the test TiDB, and filled with what a real one holds, awkward rows included. */
object OldDatabaseFixture {
    suspend fun create(): TestDatabase {
        val database = TestDatabase.create()
        val schema = OldDatabaseFixture::class.java.getResource("/reference-schema.sql")!!.readText()
        execute(database, *schema.split(";\n").map { it.trim() }.filter { it.isNotEmpty() }.toTypedArray())
        return database
    }

    fun execute(database: TestDatabase, vararg statements: String) {
        val cs = database.connectionString
        DriverManager.getConnection(cs.jdbcUrl, cs.user, cs.password).use { connection -> connection.createStatement().use { s -> statements.forEach { s.execute(it) } } }
    }

    /** Everything a small deployment has, in four organisations. Rows that point at nothing (the old schema had no foreign keys) are the ones the comments say. */
    fun fill(database: TestDatabase) =
        execute(
            database,
            // accounts: 1 signed in, 2 deleted in Clerk, 3 has no name, 4 and 5 are for the Telegram rows
            """INSERT INTO UserAccount (Id, ClerkUserId, Name, Email, CreatedAt, DeletedAt) VALUES
                (${q(1)}, 'user_alice', 'Alice Tan', 'alice@example.com', '2025-01-05 09:00:00', NULL),
                (${q(2)}, 'user_bob', 'Bob Lim', 'bob@example.com', '2025-01-06 10:30:15', '2025-06-01 12:00:00'),
                (${q(3)}, 'user_carol', NULL, NULL, '2025-02-01 00:00:00', NULL),
                (${q(4)}, 'user_dan', 'Dan Ng', NULL, '2025-02-02 08:00:00', NULL),
                (${q(5)}, 'user_eve', 'Eve Ong', 'eve@example.com', '2025-02-03 08:00:00', NULL)""",
            // tenants: every status; 14 was made by an account that is not there
            """INSERT INTO Tenant (Id, Slug, Name, TimeZone, DefaultCountryCode, SlotMinutes, Status, DeleteAfter, RequireApproval, LegacyClaimEnabled, CreatedByUserId, CreatedAt) VALUES
                (${q(11)}, 'acme', 'Acme Studio', 'Asia/Singapore', '65', 30, 1, NULL, 1, 0, ${q(1)}, '2025-01-10 08:30:00'),
                (${q(12)}, 'beta', 'Beta Club', 'Europe/London', '44', 15, 3, '2026-03-01 00:00:00', 0, 1, ${q(2)}, '2025-01-11 09:00:00'),
                (${q(13)}, 'gamma', 'Gamma Hall', 'Asia/Singapore', '65', 60, 2, NULL, 1, 0, NULL, '2025-01-12 09:00:00'),
                (${q(14)}, 'delta', 'Delta Lab', 'Asia/Tokyo', '81', 30, 1, NULL, 1, 0, ${q(99)}, '2025-01-13 09:00:00')""",
            // units: 25 is in a tenant that is not there
            """INSERT INTO Unit (Id, TenantId, Name) VALUES
                (${q(21)}, ${q(11)}, 'Design team'), (${q(22)}, ${q(11)}, 'Operations'), (${q(23)}, ${q(12)}, 'Committee'), (${q(25)}, ${q(98)}, 'Nobody''s')""",
            // members: every role, status and notification scope; 35 has a unit that is not there, 36 an account that is not there, 37 a tenant that is not there
            """INSERT INTO TenantMember (Id, TenantId, UserId, DisplayName, Phone, UnitId, Role, NotificationScope, Status, LegacyChatId, CreatedAt) VALUES
                (${q(31)}, ${q(11)}, ${q(1)}, 'Alice Tan', '6591234567', ${q(21)}, 2, 2, 1, NULL, '2025-01-10 08:31:00'),
                (${q(32)}, ${q(11)}, ${q(2)}, 'Bob Lim', '6598765432', ${q(22)}, 1, 1, 2, NULL, '2025-01-12 10:00:00'),
                (${q(33)}, ${q(11)}, NULL, 'Cara Lee', '6595550001', ${q(21)}, 1, 0, 3, NULL, '2025-01-13 10:00:00'),
                (${q(34)}, ${q(11)}, NULL, 'Dev Rao', NULL, NULL, 1, 0, 4, '555000111', '2025-01-14 10:00:00'),
                (${q(35)}, ${q(11)}, ${q(3)}, 'Erin Poh', NULL, ${q(97)}, 1, 1, 1, NULL, '2025-01-15 10:00:00'),
                (${q(36)}, ${q(11)}, ${q(96)}, 'Finn Goh', '6595550002', NULL, 1, 0, 1, NULL, '2025-01-16 10:00:00'),
                (${q(37)}, ${q(95)}, NULL, 'Ghost', NULL, NULL, 1, 0, 1, NULL, '2025-01-17 10:00:00'),
                (${q(38)}, ${q(12)}, ${q(2)}, 'Bob Lim', '6598765432', NULL, 2, 2, 1, NULL, '2025-01-18 10:00:00')""",
            // facilities: 43 is in a tenant that is not there
            """INSERT INTO Facility (Id, TenantId, Name, `Group`, AvailableToAll) VALUES
                (${q(41)}, ${q(11)}, 'Main Hall', 'Rooms', 1), (${q(42)}, ${q(11)}, 'Studio', NULL, 0), (${q(44)}, ${q(12)}, 'Clubhouse', 'Rooms', 1), (${q(43)}, ${q(94)}, 'Lost Room', NULL, 1)""",
            // facility access: 54 names a unit that is not there, 55 a facility that is not there
            """INSERT INTO FacilityUnitAccess (Id, TenantId, FacilityId, UnitId) VALUES
                (${q(51)}, ${q(11)}, ${q(42)}, ${q(21)}), (${q(52)}, ${q(11)}, ${q(42)}, ${q(22)}), (${q(54)}, ${q(11)}, ${q(42)}, ${q(93)}), (${q(55)}, ${q(11)}, ${q(92)}, ${q(21)})""",
            // bookings: 61 is whole, 62 was cancelled, 63 has no booker, 64 and 66 point at a member and a unit that are not there, 65 is for a facility that is not there
            """INSERT INTO Booking (Id, TenantId, FacilityId, StartUtc, EndUtc, Conduct, Description, PocName, PocPhone, BookedByMemberId, UpdatedByMemberId, UnitId, BatchId, Revision, CreatedAt, UpdatedAt, CancelledAt, CancelledByMemberId) VALUES
                (${q(61)}, ${q(11)}, ${q(41)}, '2025-03-01 01:00:00', '2025-03-01 02:30:00', 'Weekly sync', 'Bring the slides', 'Sam Lee', '6591112222', ${q(31)}, NULL, ${q(21)}, ${q(71)}, 1, '2025-02-20 09:15:30', '2025-02-20 09:15:30', NULL, NULL),
                (${q(62)}, ${q(11)}, ${q(41)}, '2025-03-02 01:00:00', '2025-03-02 02:00:00', 'Workshop', NULL, NULL, NULL, ${q(32)}, ${q(31)}, ${q(22)}, ${q(71)}, 3, '2025-02-20 09:15:30', '2025-02-21 11:00:00', '2025-02-21 11:00:00', ${q(31)}),
                (${q(63)}, ${q(11)}, ${q(41)}, '2025-03-03 01:00:00', '2025-03-03 02:00:00', 'No booker', NULL, NULL, NULL, ${q(91)}, NULL, NULL, NULL, 1, '2025-02-22 09:00:00', '2025-02-22 09:00:00', NULL, NULL),
                (${q(64)}, ${q(11)}, ${q(42)}, '2025-03-04 01:00:00', '2025-03-04 02:00:00', 'Gone editor', NULL, NULL, NULL, ${q(31)}, ${q(90)}, NULL, NULL, 2, '2025-02-22 09:00:00', '2025-02-23 09:00:00', NULL, NULL),
                (${q(65)}, ${q(11)}, ${q(89)}, '2025-03-05 01:00:00', '2025-03-05 02:00:00', 'No facility', NULL, NULL, NULL, ${q(31)}, NULL, NULL, NULL, 1, '2025-02-22 09:00:00', '2025-02-22 09:00:00', NULL, NULL),
                (${q(66)}, ${q(12)}, ${q(44)}, '2025-03-06 23:30:00', '2025-03-07 00:30:00', 'Late meeting', NULL, NULL, NULL, ${q(38)}, NULL, ${q(88)}, NULL, 1, '2025-02-24 09:00:00', '2025-02-24 09:00:00', NULL, NULL)""",
            // calendar: every connection status (one with microseconds); 87 is for a tenant that is not there
            """INSERT INTO CalendarConnection (Id, TenantId, CalendarId, Status, LastError, VerificationCodeHash, VerificationExpiresAt, CreatedAt) VALUES
                (${q(81)}, ${q(11)}, 'acme@group.calendar.google.com', 1, NULL, NULL, NULL, '2025-02-01 10:00:00'),
                (${q(82)}, ${q(12)}, 'beta@group.calendar.google.com', 2, 'Not shared with the service account', NULL, NULL, '2025-02-02 10:00:00'),
                (${q(83)}, ${q(13)}, 'gamma@group.calendar.google.com', 3, NULL, NULL, NULL, '2025-02-03 10:00:00'),
                (${q(84)}, ${q(14)}, 'delta@group.calendar.google.com', 4, NULL, 'abc123', '2025-02-04 10:05:00', '2025-02-04 10:00:00'),
                (${q(87)}, ${q(87)}, 'lost@group.calendar.google.com', 1, NULL, NULL, NULL, '2025-02-05 10:00:00')""",
            """INSERT INTO BookingCalendarEvent (BookingId, TenantId, CalendarId, EventId, SyncedRevision, SyncedAt) VALUES
                (${q(61)}, ${q(11)}, 'acme@group.calendar.google.com', 'evt61', 1, '2025-02-20 09:16:00'), (${q(86)}, ${q(11)}, 'acme@group.calendar.google.com', 'evt86', 1, '2025-02-20 09:16:00')""",
            // invites: 103 was made by a member that is not there, 104 is for a tenant that is not there
            """INSERT INTO TenantInvite (Id, TenantId, TokenHash, Role, UnitId, ExpiresAt, MaxUses, Uses, RevokedAt, CreatedByMemberId, CreatedAt) VALUES
                (${q(101)}, ${q(11)}, 'hash-invite-1', 2, ${q(21)}, '2025-04-01 00:00:00', 5, 1, NULL, ${q(31)}, '2025-03-01 00:00:00'),
                (${q(102)}, ${q(11)}, 'hash-invite-2', 1, NULL, '2025-04-02 00:00:00', 1, 1, '2025-03-05 12:00:00', ${q(31)}, '2025-03-02 00:00:00'),
                (${q(103)}, ${q(11)}, 'hash-invite-3', 1, ${q(22)}, '2025-04-03 00:00:00', 10, 0, NULL, ${q(80)}, '2025-03-03 00:00:00'),
                (${q(104)}, ${q(79)}, 'hash-invite-4', 1, NULL, '2025-04-04 00:00:00', 10, 0, NULL, ${q(31)}, '2025-03-04 00:00:00')""",
            // claim tokens: 113 is for an account that is not there
            """INSERT INTO MemberClaimToken (Id, UserId, TenantId, TokenHash, ExpiresAt, UsedAt) VALUES
                (${q(111)}, ${q(1)}, ${q(11)}, 'hash-claim-1', '2025-03-10 10:00:00.500000', NULL),
                (${q(112)}, ${q(2)}, ${q(11)}, 'hash-claim-2', '2025-03-11 10:00:00', '2025-03-11 09:00:00'),
                (${q(113)}, ${q(78)}, ${q(11)}, 'hash-claim-3', '2025-03-12 10:00:00', NULL)""",
            // telegram: 1 is linked, 2 has a pending token, 3 has both, 4 has neither, 5 is linked with no time, 77 is an account that is not there
            """INSERT INTO TelegramLink (Id, UserId, ChatId, LinkedAt, TokenHash, TokenExpiresAt) VALUES
                (${q(121)}, ${q(1)}, '123456789', '2025-02-10 12:00:00', NULL, NULL),
                (${q(122)}, ${q(2)}, NULL, NULL, 'hash-tg-2', '2025-02-11 12:10:00.250000'),
                (${q(123)}, ${q(3)}, '-100200300', '2025-02-12 12:00:00', 'hash-tg-3', '2025-02-12 12:10:00'),
                (${q(124)}, ${q(4)}, NULL, NULL, NULL, NULL),
                (${q(125)}, ${q(5)}, '555666777', NULL, NULL, NULL),
                (${q(126)}, ${q(77)}, '888999000', '2025-02-13 12:00:00', NULL, NULL)""",
            // roster: 133 is for a tenant that is not there
            """INSERT INTO RosterEntry (Id, TenantId, Name, Unit, Phone) VALUES
                (${q(131)}, ${q(11)}, 'Cara Lee', 'Design team', '6595550001'), (${q(132)}, ${q(11)}, 'Hugo Chan', NULL, '6595550003'), (${q(133)}, ${q(76)}, 'Ghost', NULL, '6595550004')""",
            """INSERT INTO LoginOtp (Id, Phone, CodeHash, CreatedAt) VALUES (${q(141)}, '6591234567', 'hash-otp-1', '2025-03-01 08:00:00'), (${q(142)}, '6598765432', 'hash-otp-2', '2025-03-01 08:05:00')""",
            // outbox: 151 and 152 are not done, 153 is done and 154 given up on (history), 155 has a lease and an int for the change, 156 is for a tenant that is not there, 157 has a type nobody knows
            """INSERT INTO OutboxMessage (Id, TenantId, Type, Payload, Status, Attempts, NextAttemptAt, LockedUntil, LockedBy, CreatedAt, CompletedAt, LastError) VALUES
                (${q(151)}, ${q(11)}, 'telegram.booking', '{"Change":"Created","BookingIds":["${id(61)}"],"ActorMemberId":"${id(31)}","PreviousStartUtc":null,"PreviousEndUtc":null,"Delivered":[]}', 1, 0, '2025-03-01 00:00:00.000100', NULL, NULL, '2025-03-01 00:00:00.000100', NULL, NULL),
                (${q(152)}, ${q(11)}, 'calendar.booking', '{"BookingId":"${id(61)}","Force":true}', 1, 2, '2025-03-01 00:05:00.000000', NULL, NULL, '2025-03-01 00:00:00.000200', NULL, 'Google said no'),
                (${q(153)}, ${q(11)}, 'telegram.booking', '{"Change":"Updated","BookingIds":["${id(62)}"],"ActorMemberId":"${id(31)}","PreviousStartUtc":"2025-03-01T01:00:00Z","PreviousEndUtc":"2025-03-01T02:00:00Z","Delivered":["${id(32)}"]}', 2, 1, '2025-03-01 00:00:00.000000', NULL, NULL, '2025-02-28 00:00:00.000000', '2025-03-01 00:00:01.000000', NULL),
                (${q(154)}, ${q(11)}, 'calendar.booking', '{"BookingId":"${id(62)}","Force":false}', 3, 8, '2025-03-01 00:00:00.000000', NULL, NULL, '2025-02-28 00:00:00.000000', NULL, 'Gave up'),
                (${q(155)}, ${q(11)}, 'telegram.booking', '{"Change":2,"BookingIds":["${id(62)}","${id(61)}"],"ActorMemberId":"${id(31)}","PreviousStartUtc":"2025-03-02T01:00:00+00:00","PreviousEndUtc":null,"Delivered":["${id(31)}"]}', 1, 1, '2025-03-02 00:00:00.000000', '2025-03-02 00:02:00.000000', ${q(75)}, '2025-03-02 00:00:00.000000', NULL, NULL),
                (${q(156)}, ${q(74)}, 'calendar.booking', '{"BookingId":"${id(61)}","Force":false}', 1, 0, '2025-03-03 00:00:00.000000', NULL, NULL, '2025-03-03 00:00:00.000000', NULL, NULL),
                (${q(157)}, ${q(11)}, 'future.thing', '{"Anything":1}', 1, 0, '2025-03-04 00:00:00.000000', NULL, NULL, '2025-03-04 00:00:00.000000', NULL, NULL)""",
            // audit: 162 has an actor that is not there, 163 a target that is not an id, 164 a tenant that is not there
            """INSERT INTO AuditEntry (Id, TenantId, ActorMemberId, Action, TargetType, TargetId, Summary, At) VALUES
                (${q(161)}, ${q(11)}, ${q(31)}, 'booking.created', 'Booking', ${q(61)}, 'Booked Main Hall', '2025-02-20 09:15:30.123456'),
                (${q(162)}, ${q(11)}, ${q(73)}, 'facility.created', 'Facility', ${q(41)}, 'Added Main Hall', '2025-02-19 09:00:00'),
                (${q(163)}, ${q(11)}, NULL, 'tenant.updated', 'Tenant', 'not-an-id', 'Changed the slot length', '2025-02-18 09:00:00'),
                (${q(164)}, ${q(72)}, NULL, 'tenant.updated', NULL, NULL, 'Lost', '2025-02-17 09:00:00')""",
        )
}
