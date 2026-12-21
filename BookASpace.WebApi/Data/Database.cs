using SqlSugar;

namespace BookASpace.WebApi.Data;

/// <summary>A transaction. Disposing it without <see cref="Commit"/> rolls it back and lets go of its locks.</summary>
public sealed class DatabaseTransaction(SqlSugarTransactionAdo transaction) : IDisposable
{
    public void Commit() => transaction.CommitTran();

    public void Dispose() => transaction.Dispose();
}

/// <summary>Where a unit of work that spans repositories begins and ends.</summary>
public sealed class Database(ISqlSugarClient sql)
{
    public DatabaseTransaction BeginTransaction() => new(sql.Ado.UseTran());
}
