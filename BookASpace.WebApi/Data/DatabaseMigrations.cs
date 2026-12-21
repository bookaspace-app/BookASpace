using System.Reflection;
using DbUp;
using DbUp.Engine;
using DbUp.Engine.Output;
using MySqlConnector;

namespace BookASpace.WebApi.Data;

/// <summary>
/// The versioned SQL scripts in <c>Data/Migrations</c>, applied in name order by DbUp. DbUp keeps what it has applied in
/// the <c>schemaversions</c> table.
/// </summary>
public static class DatabaseMigrations
{
    /// <summary>The scripts that have not been applied to the database yet. Changes nothing.</summary>
    public static IReadOnlyList<string> Pending(string connectionString) =>
        Engine(connectionString).GetScriptsToExecute().Select(script => script.Name).ToList();

    /// <summary>
    /// Whether the server's clock zone is UTC. The database stamps <c>updated_at</c> itself, in that zone, and the API reads
    /// every stored time as UTC.
    /// </summary>
    public static bool ServerIsUtc(string connectionString)
    {
        using var connection = new MySqlConnection(connectionString);
        connection.Open();
        using var command = new MySqlCommand("SELECT TIMESTAMPDIFF(MINUTE, UTC_TIMESTAMP(), NOW())", connection);
        return Convert.ToInt64(command.ExecuteScalar()) == 0;
    }

    /// <summary>Creates the database if it is not there, which a fresh server does not have.</summary>
    public static void EnsureDatabase(string connectionString, IUpgradeLog log) =>
        DbUp.EnsureDatabase.For.MySqlDatabase(ForDbUp(connectionString), log);

    /// <summary>Applies every pending script and stops at the first one that fails.</summary>
    public static DatabaseUpgradeResult Apply(string connectionString, IUpgradeLog? log = null) =>
        Engine(connectionString, log).PerformUpgrade();

    /// <summary>DbUp writes local times to its journal, which a connection that says all times are UTC refuses.</summary>
    private static string ForDbUp(string connectionString) =>
        new MySqlConnectionStringBuilder(connectionString) { DateTimeKind = MySqlDateTimeKind.Unspecified }.ConnectionString;

    private static UpgradeEngine Engine(string connectionString, IUpgradeLog? log = null)
    {
        var builder = DeployChanges
            .To.MySqlDatabase(ForDbUp(connectionString))
            .WithScriptsEmbeddedInAssembly(Assembly.GetExecutingAssembly(), name => name.EndsWith(".sql", StringComparison.Ordinal));
        builder = log is null ? builder.LogToNowhere() : builder.LogTo(log);
        return builder.Build();
    }
}
