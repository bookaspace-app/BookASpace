using BookASpace.WebApi.Data;
using ConsoleAppFramework;
using DbUp.Engine.Output;
using SqlSugar;

namespace BookASpace.DbMigrator.Commands;

public class ApplyCommand(ISqlSugarClient sql)
{
    /// <summary>
    /// Applies the versioned SQL scripts that the database does not have yet. A script that was applied is never run again.
    /// </summary>
    /// <param name="createDatabase">Create the database first if it isn't there, for a fresh server.</param>
    [Command("apply")]
    public int Apply(bool createDatabase = false)
    {
        var connectionString = sql.CurrentConnectionConfig.ConnectionString;
        IUpgradeLog log = new ConsoleUpgradeLog();

        if (createDatabase)
        {
            DatabaseMigrations.EnsureDatabase(connectionString, log);
        }

        return DatabaseMigrations.Apply(connectionString, log).Successful ? 0 : 1;
    }
}
