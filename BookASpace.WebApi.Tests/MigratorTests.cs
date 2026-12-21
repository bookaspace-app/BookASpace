using System.Diagnostics;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Tests.Data;
using MySqlConnector;

namespace BookASpace.WebApi.Tests;

public class MigratorTests
{
    [Test]
    public async Task Applying_creates_the_tables_and_applying_again_does_nothing()
    {
        await using var database = await TestDatabase.CreateAsync();

        await Assert.That(DatabaseMigrations.Pending(database.ConnectionString)).IsNotEmpty();
        await database.MigrateAsync();
        await database.MigrateAsync();

        await Assert.That(DatabaseMigrations.Pending(database.ConnectionString)).IsEmpty();
        await Assert.That(await database.CreateClient().Queryable<BookASpace.WebApi.Data.Entities.Facility>().CountAsync()).IsEqualTo(0);
    }

    [Test]
    public async Task The_schema_has_real_foreign_keys()
    {
        await using var database = await TestDatabase.CreateAsync();
        await database.MigrateAsync();

        var count = await database.CreateClient().Ado.GetIntAsync(
            "SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema = @name",
            new { name = database.Name }
        );

        await Assert.That(count).IsGreaterThan(20);
    }

    [Test]
    public async Task The_title_column_is_as_long_as_the_rule_for_titles()
    {
        await using var database = await TestDatabase.CreateAsync();
        await database.MigrateAsync();

        var length = await database.CreateClient().Ado.GetIntAsync(
            "SELECT character_maximum_length FROM information_schema.columns WHERE table_schema = @name AND table_name = 'bookings' AND column_name = 'title'",
            new { name = database.Name }
        );

        await Assert.That(length).IsEqualTo(Bookings.BookingRules.MaxTitleLength);
    }

    // What a pipeline sees: the exit code, and where the connection string comes from

    [Test]
    public async Task Applying_can_create_the_database_first()
    {
        var name = $"bookaspace_test_{Guid.NewGuid():N}";
        var server = await TestDatabase.ServerAsync();
        var connectionString = new MySqlConnectionStringBuilder(server) { Database = name }.ConnectionString;
        try
        {
            var result = await RunAsync(connectionString, "apply", "--create-database");

            await Assert.That(result.ExitCode).IsEqualTo(0).Because(result.Output);
            await Assert.That(DatabaseMigrations.Pending(connectionString)).IsEmpty();
        }
        finally
        {
            await using var connection = new MySqlConnection(server);
            await connection.OpenAsync();
            await new MySqlCommand($"DROP DATABASE IF EXISTS `{name}`", connection).ExecuteNonQueryAsync();
        }
    }

    [Test]
    public async Task Applying_fails_when_the_database_is_not_there_and_it_may_not_create_it()
    {
        var connectionString = new MySqlConnectionStringBuilder(await TestDatabase.ServerAsync()) { Database = $"bookaspace_missing_{Guid.NewGuid():N}" }.ConnectionString;

        var result = await RunAsync(connectionString, "apply");

        await Assert.That(result.ExitCode).IsNotEqualTo(0);
    }

    [Test]
    public async Task Running_without_a_connection_string_fails_and_says_why()
    {
        var result = await RunAsync(connectionString: null, "apply");

        await Assert.That(result.ExitCode).IsNotEqualTo(0);
        await Assert.That(result.Output).Contains("ConnectionStrings:db is required");
    }

    [Test]
    public async Task The_commands_are_listed_and_those_that_read_google_are_gone()
    {
        await using var database = await TestDatabase.CreateAsync();

        var result = await RunAsync(database.ConnectionString, "--help");

        foreach (var command in new[] { "apply", "promote-admin", "suspend", "list-tenants", "purge-tenants" })
        {
            await Assert.That(result.Output).Contains(command);
        }

        await Assert.That(result.Output).DoesNotContain("diff");
        await Assert.That(result.Output).DoesNotContain("import-legacy");
    }

    private static async Task<(int ExitCode, string Output)> RunAsync(string? connectionString, params string[] arguments)
    {
        var dll = Path.Combine(AppContext.BaseDirectory, "BookASpace.DbMigrator.dll");
        var start = new ProcessStartInfo("dotnet") { RedirectStandardOutput = true, RedirectStandardError = true };
        start.ArgumentList.Add(dll);
        foreach (var argument in arguments)
        {
            start.ArgumentList.Add(argument);
        }

        start.Environment.Remove("ConnectionStrings__db");
        if (connectionString is not null)
        {
            start.Environment["ConnectionStrings__db"] = connectionString;
        }

        using var process = Process.Start(start)!;
        var output = process.StandardOutput.ReadToEndAsync();
        var error = process.StandardError.ReadToEndAsync();
        await process.WaitForExitAsync();
        return (process.ExitCode, await output + await error);
    }
}
