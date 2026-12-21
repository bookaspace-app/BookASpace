using System.Diagnostics;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tests.Data;
using MySqlConnector;
using SqlSugar;

namespace BookASpace.WebApi.Tests;

/// <summary>
/// The importer on the database of the old version: made from <c>reference-schema.sql</c> on the test TiDB and filled with what a real
/// one holds, awkward rows included. The importer runs as a program, as a person runs it.
/// </summary>
public class ImportTests
{
    /// <summary><c>Id(7)</c> is <c>00000000-0000-0000-0000-000000000007</c>, so a test can say which row of the fixture it means.</summary>
    private static Guid Id(int n) => Guid.Parse($"00000000-0000-0000-0000-{n:D12}");

    private static DateTimeOffset At(string utc) => DateTimeOffset.Parse(utc, null, System.Globalization.DateTimeStyles.AssumeUniversal);

    private sealed record Result(int ExitCode, string Output, string Errors)
    {
        /// <summary>The numbers in the report's row for the table: fetched, created, updated, skipped, failed.</summary>
        public int[] Counts(string table)
        {
            var match = Regex.Match(Output, $@"(?m)^{Regex.Escape(table)} {{2,}}(\d+) +(\d+) +(\d+) +(\d+) +(\d+)\r?$");
            return match.Success ? match.Groups.Cast<Group>().Skip(1).Select(g => int.Parse(g.Value)).ToArray() : throw new InvalidOperationException($"No row for {table} in:\n{Output}\n{Errors}");
        }
    }

    private sealed class Databases(TestDatabase old, TestDatabase current) : IAsyncDisposable
    {
        public TestDatabase Old { get; } = old;
        public TestDatabase New { get; } = current;
        public SqlSugarScope Db { get; } = current.CreateClient();

        public async ValueTask DisposeAsync()
        {
            Db.Dispose();
            await Old.DisposeAsync();
            await New.DisposeAsync();
        }

        public Task<Result> RunAsync(params string[] arguments) => ImportTests.RunAsync(Old.ConnectionString, New.ConnectionString, arguments);

        public void ExecuteOnOld(string sql) => ImportTests.Execute(Old, sql);
    }

    /// <summary>The old database with everything in it, and a new one with the schema.</summary>
    private static async Task<Databases> CreateAsync(bool fill = true)
    {
        var old = await TestDatabase.CreateAsync();
        Execute(old, File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "Importing", "reference-schema.sql")));
        if (fill)
        {
            Execute(old, File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "Importing", "old-database-data.sql")));
        }

        var current = await TestDatabase.CreateAsync();
        await current.MigrateAsync();
        return new Databases(old, current);
    }

    private static void Execute(TestDatabase database, string script)
    {
        using var connection = new MySqlConnection(database.ConnectionString);
        connection.Open();
        // Not one statement for each line: the SQL files have them end with a semicolon and a new line
        foreach (var statement in script.Split(";\n", StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).Where(s => s.Length > 0))
        {
            using var command = new MySqlCommand(statement, connection);
            command.ExecuteNonQuery();
        }
    }

    private static async Task<Result> RunAsync(string? source, string? target, params string[] arguments)
    {
        var start = new ProcessStartInfo("dotnet") { RedirectStandardOutput = true, RedirectStandardError = true };
        start.ArgumentList.Add(Path.Combine(AppContext.BaseDirectory, "BookASpace.Importer.dll"));
        foreach (var argument in arguments)
        {
            start.ArgumentList.Add(argument);
        }

        start.Environment.Remove("ConnectionStrings__db");
        start.Environment.Remove("Import__Source");
        if (target is not null)
        {
            start.Environment["ConnectionStrings__db"] = target;
        }

        if (source is not null)
        {
            start.Environment["Import__Source"] = source;
        }

        using var process = Process.Start(start)!;
        var output = process.StandardOutput.ReadToEndAsync();
        var errors = process.StandardError.ReadToEndAsync();
        await process.WaitForExitAsync();
        return new Result(process.ExitCode, await output, await errors);
    }

    private static string[] Tables =>
        ["accounts", "tenants", "teams", "members", "facilities", "facility_teams", "bookings", "calendar_connections", "booking_calendar_events", "invites", "member_claim_tokens", "telegram_links", "telegram_link_tokens", "roster_entries", "login_codes", "outbox_messages", "audit_entries"];

    private static int Rows(Databases databases, string table) => databases.Db.Ado.GetInt($"SELECT COUNT(*) FROM `{table}`");

    [Test]
    public async Task Every_table_of_the_old_database_arrives_in_the_new_one_with_the_same_ids()
    {
        await using var databases = await CreateAsync();

        var result = await databases.RunAsync();

        // Some rows point at nothing, as the old schema had no foreign keys: they are in the report, and the exit code says so
        await Assert.That(result.ExitCode).IsEqualTo(2).Because(result.Output + result.Errors);
        var db = databases.Db;

        var bob = db.Queryable<UserAccount>().InSingle(Id(2));
        await Assert.That(bob.ClerkUserId).IsEqualTo("user_bob");
        await Assert.That(bob.DeletedAt).IsEqualTo(At("2025-06-01T12:00:00Z"));
        await Assert.That(bob.CreatedAt).IsEqualTo(At("2025-01-06T10:30:15Z"));
        await Assert.That(db.Queryable<UserAccount>().InSingle(Id(3)).Name).IsNull();

        var beta = db.Queryable<Tenant>().InSingle(Id(12));
        await Assert.That(beta.Slug).IsEqualTo("beta");
        await Assert.That(beta.TimeZone).IsEqualTo("Europe/London");
        await Assert.That(beta.SlotMinutes).IsEqualTo(15);
        await Assert.That(beta.Status).IsEqualTo(TenantStatus.PendingDeletion);
        await Assert.That(beta.DeleteAfter).IsEqualTo(At("2026-03-01T00:00:00Z"));
        await Assert.That(beta.RequiresApproval).IsFalse();
        await Assert.That(beta.IsClaimingEnabled).IsTrue();
        await Assert.That(beta.CreatedByAccountId).IsEqualTo(Id(2));
        await Assert.That(beta.UpdatedAt).IsEqualTo(beta.CreatedAt);
        await Assert.That(db.Queryable<Tenant>().InSingle(Id(13)).Status).IsEqualTo(TenantStatus.Suspended);
        await Assert.That(db.Queryable<Tenant>().InSingle(Id(14)).CreatedByAccountId).IsNull();

        await Assert.That(db.Queryable<Team>().Where(t => t.TenantId == Id(11)).OrderBy(t => t.Name).Select(t => t.Name).ToList()).IsEquivalentTo(["Design team", "Operations"]);
        await Assert.That(db.Queryable<Team>().InSingle(Id(25))).IsNull();

        var alice = db.Queryable<TenantMember>().InSingle(Id(31));
        await Assert.That((alice.AccountId, alice.TeamId, alice.Role, alice.NotificationScope, alice.Status)).IsEqualTo((Id(1), Id(21), MemberRole.Admin, NotificationScope.All, MemberStatus.Active));
        await Assert.That(db.Queryable<TenantMember>().InSingle(Id(33)).Status).IsEqualTo(MemberStatus.Unclaimed);
        await Assert.That(db.Queryable<TenantMember>().InSingle(Id(34)).LegacyTelegramChatId).IsEqualTo("555000111");
        await Assert.That(db.Queryable<TenantMember>().InSingle(Id(37))).IsNull();

        var studio = db.Queryable<Facility>().InSingle(Id(42));
        await Assert.That((studio.Category, studio.IsAvailableToAll)).IsEqualTo(((string?)null, false));
        await Assert.That(db.Queryable<FacilityTeam>().Where(l => l.FacilityId == Id(42)).Select(l => l.TeamId).ToList()).IsEquivalentTo([Id(21), Id(22)]);
        await Assert.That(db.Queryable<Facility>().InSingle(Id(43))).IsNull();

        var booking = db.Queryable<Booking>().InSingle(Id(62));
        await Assert.That((booking.Title, booking.StartsAt, booking.EndsAt, booking.Revision)).IsEqualTo(("Workshop", At("2025-03-02T01:00:00Z"), At("2025-03-02T02:00:00Z"), 3));
        await Assert.That((booking.BookedByMemberId, booking.UpdatedByMemberId, booking.CancelledByMemberId, booking.TeamId, booking.BatchId)).IsEqualTo((Id(32), Id(31), Id(31), Id(22), Id(71)));
        await Assert.That(booking.CancelledAt).IsEqualTo(At("2025-02-21T11:00:00Z"));
        await Assert.That(db.Queryable<Booking>().InSingle(Id(61)).ContactPhone).IsEqualTo("6591112222");
        await Assert.That(db.Queryable<Booking>().InSingle(Id(64)).UpdatedByMemberId).IsNull();
        await Assert.That(db.Queryable<Booking>().InSingle(Id(66)).TeamId).IsNull();
        await Assert.That(db.Queryable<Booking>().InSingle(Id(63))).IsNull();
        await Assert.That(db.Queryable<Booking>().InSingle(Id(65))).IsNull();

        var delta = db.Queryable<CalendarConnection>().InSingle(Id(14));
        await Assert.That((delta.Status, delta.VerificationCodeHash, delta.VerificationExpiresAt)).IsEqualTo((CalendarConnectionStatus.Pending, "abc123", (DateTimeOffset?)At("2025-02-04T10:05:00Z")));
        await Assert.That(db.Queryable<CalendarConnection>().InSingle(Id(12)).LastError).IsEqualTo("Not shared with the service account");
        await Assert.That(db.Queryable<CalendarConnection>().InSingle(Id(87))).IsNull();
        await Assert.That(db.Queryable<BookingCalendarEvent>().InSingle(Id(61)).EventId).IsEqualTo("evt61");
        await Assert.That(db.Queryable<BookingCalendarEvent>().InSingle(Id(86))).IsNull();

        await Assert.That(db.Queryable<TenantInvite>().InSingle(Id(101)).Role).IsEqualTo(MemberRole.Admin);
        await Assert.That(db.Queryable<TenantInvite>().InSingle(Id(103)).CreatedByMemberId).IsNull();
        await Assert.That(db.Queryable<TenantInvite>().InSingle(Id(104))).IsNull();
        await Assert.That(db.Queryable<MemberClaimToken>().InSingle(Id(111)).ExpiresAt).IsEqualTo(At("2025-03-10T10:00:00.5Z"));
        await Assert.That(db.Queryable<MemberClaimToken>().InSingle(Id(113))).IsNull();

        await Assert.That(db.Queryable<RosterEntry>().InSingle(Id(131)).TeamName).IsEqualTo("Design team");
        await Assert.That(db.Queryable<RosterEntry>().InSingle(Id(133))).IsNull();
        await Assert.That(db.Queryable<LoginCode>().InSingle("6591234567").CodeHash).IsEqualTo("hash-otp-1");

        // The same time to the microsecond, and the old text of what was said
        var audit = db.Queryable<AuditEntry>().InSingle(Id(161));
        await Assert.That(audit.OccurredAt).IsEqualTo(At("2025-02-20T09:15:30.123456Z"));
        await Assert.That(db.Queryable<AuditEntry>().InSingle(Id(162)).ActorMemberId).IsNull();
        await Assert.That(db.Queryable<AuditEntry>().InSingle(Id(163)).TargetId).IsNull();
        await Assert.That(db.Queryable<AuditEntry>().InSingle(Id(164))).IsNull();
    }

    [Test]
    public async Task Enums_are_stored_by_name_and_the_old_scope_called_unit_is_now_team()
    {
        await using var databases = await CreateAsync();
        await databases.RunAsync();

        // Bob's scope was 1, which the old system called Unit
        await Assert.That(databases.Db.Ado.GetString("SELECT notification_scope FROM members WHERE id = @id", new { id = Id(32) })).IsEqualTo("Team");
        await Assert.That(databases.Db.Ado.GetString("SELECT notification_scope FROM members WHERE id = @id", new { id = Id(31) })).IsEqualTo("All");
        await Assert.That(databases.Db.Ado.GetString("SELECT status FROM members WHERE id = @id", new { id = Id(32) })).IsEqualTo("Pending");
        await Assert.That(databases.Db.Ado.GetString("SELECT status FROM tenants WHERE id = @id", new { id = Id(12) })).IsEqualTo("PendingDeletion");
        await Assert.That(databases.Db.Ado.GetString("SELECT status FROM calendar_connections WHERE tenant_id = @id", new { id = Id(13) })).IsEqualTo("Disabled");
        await Assert.That(databases.Db.Ado.GetString("SELECT `role` FROM invites WHERE id = @id", new { id = Id(101) })).IsEqualTo("Admin");
    }

    [Test]
    public async Task A_telegram_link_of_the_old_database_becomes_a_link_and_a_token()
    {
        await using var databases = await CreateAsync();
        var result = await databases.RunAsync();
        var db = databases.Db;

        // 1 is linked, 2 has a pending token, 3 has both, 4 has neither, 5 is linked with no time, 77 is an account that is not there
        await Assert.That(db.Queryable<TelegramLink>().Select(l => l.AccountId).ToList()).IsEquivalentTo([Id(1), Id(3), Id(5)]);
        await Assert.That(db.Queryable<TelegramLinkToken>().Select(t => t.AccountId).ToList()).IsEquivalentTo([Id(2), Id(3)]);
        await Assert.That(db.Queryable<TelegramLink>().InSingle(Id(1)).ChatId).IsEqualTo("123456789");
        await Assert.That(db.Queryable<TelegramLink>().InSingle(Id(3)).ChatId).IsEqualTo("-100200300");
        await Assert.That(db.Queryable<TelegramLinkToken>().InSingle(Id(2)).ExpiresAt).IsEqualTo(At("2025-02-11T12:10:00.25Z"));
        // No time on the old row: the time the account was made
        await Assert.That(db.Queryable<TelegramLink>().InSingle(Id(5)).LinkedAt).IsEqualTo(At("2025-02-03T08:00:00Z"));
        await Assert.That(result.Counts("telegram_links")[4]).IsEqualTo(1);
        await Assert.That(result.Output).Contains("neither a chat nor a token");
    }

    [Test]
    public async Task Only_messages_still_to_be_sent_are_carried_over_and_their_payload_is_in_the_new_shape()
    {
        await using var databases = await CreateAsync();
        var result = await databases.RunAsync();
        var db = databases.Db;

        // 151, 152 and 155 are pending. 153 and 154 are history, 156 is for a tenant that is not there
        await Assert.That(db.Queryable<OutboxMessage>().Select(m => m.Id).ToList()).IsEquivalentTo([Id(151), Id(152), Id(155), Id(157)]);
        await Assert.That(db.Queryable<OutboxMessage>().Select(m => m.Status).ToList().Distinct()).IsEquivalentTo([OutboxStatus.Pending]);

        var calendar = db.Queryable<OutboxMessage>().InSingle(Id(152));
        await Assert.That(calendar.Attempts).IsEqualTo(2);
        await Assert.That(calendar.LastError).IsEqualTo("Google said no");
        await Assert.That(JsonNode.Parse(calendar.Payload)!["BookingId"]!.GetValue<Guid>()).IsEqualTo(Id(61));
        await Assert.That(JsonNode.Parse(calendar.Payload)!["Force"]!.GetValue<bool>()).IsTrue();

        // 155 had a number for the change, and a lease
        var telegram = db.Queryable<OutboxMessage>().InSingle(Id(155));
        var payload = JsonNode.Parse(telegram.Payload)!;
        await Assert.That(payload["Change"]!.GetValue<string>()).IsEqualTo("Cancelled");
        await Assert.That(payload["BookingIds"]!.AsArray().Select(i => i!.GetValue<Guid>())).IsEquivalentTo([Id(62), Id(61)]);
        await Assert.That(payload["PreviousStartUtc"]!.GetValue<DateTimeOffset>()).IsEqualTo(At("2025-03-02T01:00:00Z"));
        await Assert.That(telegram.LockedUntil).IsNull();
        await Assert.That(telegram.LockedBy).IsNull();

        // Fetched, created, updated, skipped (the two that are history), failed (the tenant that is not there)
        await Assert.That(string.Join(",", result.Counts("outbox_messages"))).IsEqualTo("7,4,0,2,1");
        await Assert.That(result.Output).Contains("history");
    }

    [Test]
    public async Task What_the_old_system_called_a_unit_is_a_team_in_the_audit_trail()
    {
        await using var databases = await CreateAsync();
        var result = await databases.RunAsync();

        var entry = databases.Db.Queryable<AuditEntry>().InSingle(Id(165));
        await Assert.That((entry.Action, entry.TargetType)).IsEqualTo(("team.renamed", "team"));
        await Assert.That(result.Output).Contains("changed to team");
    }

    [Test]
    public async Task A_title_that_is_too_long_for_the_new_column_is_cut_and_said_so()
    {
        await using var databases = await CreateAsync();
        var result = await databases.RunAsync();

        var title = databases.Db.Queryable<Booking>().InSingle(Id(67)).Title;
        await Assert.That(title.Length).IsEqualTo(Bookings.BookingRules.MaxTitleLength);
        await Assert.That(result.Output).Contains("cut to fit");
    }

    [Test]
    public async Task Rows_that_point_at_nothing_are_in_the_report_and_the_rest_of_the_run_goes_on()
    {
        await using var databases = await CreateAsync();

        var result = await databases.RunAsync();

        await Assert.That(result.ExitCode).IsEqualTo(2);
        // 37 is for a tenant that is not there, and 63 has no booker: the rows that depend on a failed row fail with it, as they would at a foreign key
        await Assert.That(result.Output).Contains("Failed rows:");
        await Assert.That(result.Output).Contains($"members {Id(37)}: its organization {Id(95)} is not in the old database");
        await Assert.That(result.Output).Contains($"bookings {Id(63)}: its member {Id(91)} is not in the old database");
        await Assert.That(result.Output).Contains($"bookings {Id(65)}: its facility {Id(89)} is not in the old database");
        await Assert.That(result.Output).Contains($"facility_teams {Id(42)}/{Id(93)}");
        // A reference that is only optional is let go, and counted, and no row is lost for it
        await Assert.That(result.Output).Contains("Booking.UnitId: its team is not in the old database, set to none: 1");
        await Assert.That(string.Join(",", result.Counts("bookings"))).IsEqualTo("7,5,0,0,2");
    }

    [Test]
    public async Task Running_it_again_creates_nothing_and_changes_nothing()
    {
        await using var databases = await CreateAsync();
        await databases.RunAsync();
        var before = Tables.ToDictionary(t => t, t => Rows(databases, t));
        var stamp = databases.Db.Ado.GetString("SELECT MAX(updated_at) FROM tenants");

        var again = await databases.RunAsync();

        await Assert.That(again.ExitCode).IsEqualTo(2);
        foreach (var table in Tables)
        {
            var counts = again.Counts(table);
            await Assert.That(counts[1]).IsEqualTo(0).Because($"{table} created");
            await Assert.That(counts[2]).IsEqualTo(0).Because($"{table} updated");
            await Assert.That(Rows(databases, table)).IsEqualTo(before[table]).Because(table);
        }

        await Assert.That(databases.Db.Ado.GetString("SELECT MAX(updated_at) FROM tenants")).IsEqualTo(stamp);
    }

    [Test]
    public async Task A_row_that_changed_in_the_old_database_is_updated_and_one_that_is_new_is_added()
    {
        await using var databases = await CreateAsync();
        await databases.RunAsync();
        databases.ExecuteOnOld($"UPDATE Facility SET Name = 'Main Hall (renamed)' WHERE Id = '{Id(41)}';\nINSERT INTO Unit (Id, TenantId, Name) VALUES ('{Id(26)}', '{Id(11)}', 'Newcomers');\n");

        var again = await databases.RunAsync();

        await Assert.That(again.Counts("facilities")[2]).IsEqualTo(1);
        await Assert.That(again.Counts("teams")[1]).IsEqualTo(1);
        await Assert.That(databases.Db.Queryable<Facility>().InSingle(Id(41)).Name).IsEqualTo("Main Hall (renamed)");
        await Assert.That(databases.Db.Queryable<Team>().InSingle(Id(26)).Name).IsEqualTo("Newcomers");
    }

    [Test]
    public async Task A_dry_run_reads_and_reports_and_writes_nothing()
    {
        await using var databases = await CreateAsync();

        var dry = await databases.RunAsync("--dry-run");

        await Assert.That(dry.ExitCode).IsEqualTo(2);
        await Assert.That(dry.Output).Contains("Dry run");
        foreach (var table in Tables)
        {
            await Assert.That(Rows(databases, table)).IsEqualTo(0).Because(table);
        }

        // It says what a real run does
        var real = await databases.RunAsync();
        foreach (var table in Tables)
        {
            await Assert.That(string.Join(",", dry.Counts(table))).IsEqualTo(string.Join(",", real.Counts(table))).Because(table);
        }
    }

    [Test]
    public async Task The_old_database_is_not_changed()
    {
        await using var databases = await CreateAsync();
        string Fingerprint() => string.Join("|", new[] { "UserAccount", "Tenant", "TenantMember", "Booking", "OutboxMessage", "TelegramLink", "AuditEntry" }.Select(t => databases.Old.CreateClient().Ado.GetString($"SELECT COUNT(*) FROM `{t}`")));
        var before = Fingerprint();

        await databases.RunAsync();

        await Assert.That(Fingerprint()).IsEqualTo(before);
    }

    [Test]
    public async Task An_empty_old_database_imports_nothing_and_succeeds()
    {
        await using var databases = await CreateAsync(fill: false);

        var result = await databases.RunAsync();

        await Assert.That(result.ExitCode).IsEqualTo(0).Because(result.Output + result.Errors);
        await Assert.That(string.Join(",", result.Counts("accounts"))).IsEqualTo("0,0,0,0,0");
    }

    [Test]
    public async Task It_will_not_copy_a_database_onto_itself_or_run_without_both_connections()
    {
        await using var databases = await CreateAsync();

        var same = await RunAsync(databases.New.ConnectionString, databases.New.ConnectionString);
        var noSource = await RunAsync(null, databases.New.ConnectionString);
        var noTarget = await RunAsync(databases.Old.ConnectionString, null);

        await Assert.That(same.ExitCode).IsEqualTo(64);
        await Assert.That(same.Errors).Contains("same one");
        await Assert.That(noSource.ExitCode).IsEqualTo(64);
        await Assert.That(noTarget.ExitCode).IsEqualTo(64);
    }

    [Test]
    public async Task It_stops_when_the_new_database_has_not_been_migrated()
    {
        await using var old = await TestDatabase.CreateAsync();
        await using var empty = await TestDatabase.CreateAsync();

        var result = await RunAsync(old.ConnectionString, empty.ConnectionString);

        await Assert.That(result.ExitCode).IsEqualTo(1);
        await Assert.That(result.Errors).Contains("Run the migrator");
    }

    [Test]
    public async Task It_stops_when_the_source_is_not_the_old_database()
    {
        await using var databases = await CreateAsync();
        await using var elsewhere = await TestDatabase.CreateAsync();

        var result = await RunAsync(elsewhere.ConnectionString, databases.New.ConnectionString);

        await Assert.That(result.ExitCode).IsEqualTo(1);
        await Assert.That(result.Errors).Contains("Is it the old BookASpace database?");
    }
}
