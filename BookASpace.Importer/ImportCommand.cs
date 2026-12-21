using BookASpace.WebApi.Data;
using ConsoleAppFramework;
using MySqlConnector;

namespace BookASpace.Importer;

/// <summary>
/// The command line. The old database is <c>--source</c> or <c>Import__Source</c>, and the new one is the API's <c>ConnectionStrings__db</c>.
/// Both are MySQL connection strings, and they are never printed.
/// </summary>
public sealed class ImportCommand
{
    public const int FailedRows = 2;
    public const int Stopped = 1;
    public const int Usage = 64;

    /// <summary>
    /// Copies the database of the old version into the new database, which ConnectionStrings__db names and which has to have been migrated.
    /// Safe to run again: unchanged rows are skipped, changed rows are updated, new rows are added.
    /// Exit code: 0 all imported, 2 some rows failed, 1 stopped, 64 bad arguments.
    /// </summary>
    /// <param name="source">The connection string of the old database, which names it. Only ever read. Or Import__Source. Use a login that can only read.</param>
    /// <param name="dryRun">Read, map and compare, and write nothing. Prints the same report.</param>
    [Command("")]
    public static int Import(string? source = null, bool dryRun = false)
    {
        source ??= Environment.GetEnvironmentVariable("Import__Source");
        var target = Environment.GetEnvironmentVariable("ConnectionStrings__db");
        if (!Names(source) || !Names(target))
        {
            Console.Error.WriteLine("Import__Source (or --source) and ConnectionStrings__db have to be connection strings that name a database.");
            return Usage;
        }

        if (SameDatabase(source!, target!))
        {
            Console.Error.WriteLine("The old and the new database are the same one. The importer would copy a database onto itself.");
            return Usage;
        }

        try
        {
            var pending = DatabaseMigrations.Pending(target!);
            if (pending.Count > 0)
            {
                Console.Error.WriteLine($"The new database does not have the schema this version needs (missing {string.Join(", ", pending)}). Run the migrator with `apply` on it first.");
                return Stopped;
            }

            // The times the old rows had are copied as they are, so nothing stamps them
            using var db = SqlSugarClientFactory.Create(target!, stampUpdatedAt: false);
            using var old = new SourceDatabase(source!);
            Console.WriteLine(dryRun ? "Dry run: nothing will be written." : "Importing.");
            var report = new Importer(old, db, dryRun, Console.WriteLine).Run();
            Console.WriteLine(report.Render(dryRun ? "Dry run (nothing was written):" : "Import:"));
            return report.Failed == 0 ? 0 : FailedRows;
        }
        catch (Exception e)
        {
            var sql = e as MySqlException ?? e.InnerException as MySqlException;
            Console.Error.WriteLine($"Stopped: {e.Message.Split('\n')[0]}" + (sql is null ? "" : $" (error {sql.Number})"));
            return Stopped;
        }
    }

    private static bool Names(string? connectionString)
    {
        try
        {
            return !string.IsNullOrWhiteSpace(connectionString) && !string.IsNullOrEmpty(new MySqlConnectionStringBuilder(connectionString).Database);
        }
        catch (ArgumentException)
        {
            return false;
        }
    }

    private static bool SameDatabase(string a, string b)
    {
        MySqlConnectionStringBuilder first = new(a), second = new(b);
        return string.Equals(first.Server, second.Server, StringComparison.OrdinalIgnoreCase) && first.Port == second.Port && first.Database == second.Database;
    }
}
