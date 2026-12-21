using System.Data;
using MySqlConnector;

namespace BookASpace.Importer;

/// <summary>Why one row can not be imported: it goes in the report, and the run goes on.</summary>
public sealed class Rejected(string reason) : Exception(reason)
{
    public string Reason { get; } = reason;
}

/// <summary>One row of the old database, by the old column names. Reading what the row can not have is a <see cref="Rejected"/>.</summary>
public sealed class SourceRow(Dictionary<string, object?> values)
{
    public string? TextOrNull(string column) => values[column] is { } value ? Convert.ToString(value) : null;

    public string Text(string column) => TextOrNull(column) ?? throw new Rejected($"{column} is empty");

    public Guid? IdOrNull(string column) =>
        TextOrNull(column) is { } text ? (Guid.TryParse(text, out var id) ? id : throw new Rejected($"{column} is not an ID")) : null;

    public Guid Id(string column) => IdOrNull(column) ?? throw new Rejected($"{column} is empty");

    public int Int(string column) => values[column] is { } value ? Convert.ToInt32(value) : throw new Rejected($"{column} is empty");

    public bool Bool(string column) => values[column] is { } value ? Convert.ToInt32(value) != 0 : throw new Rejected($"{column} is empty");

    /// <summary>The old datetime columns hold UTC, in the seconds or microseconds the column has.</summary>
    public DateTimeOffset? TimeOrNull(string column) =>
        values[column] switch
        {
            null => null,
            DateTime time => new DateTimeOffset(DateTime.SpecifyKind(time, DateTimeKind.Utc)),
            _ => throw new Rejected($"{column} is not a date and time"),
        };

    public DateTimeOffset Time(string column) => TimeOrNull(column) ?? throw new Rejected($"{column} is empty");
}

/// <summary>
/// The old database, read and never written: one connection, in one transaction at repeatable read, so every table is read as it
/// was when the run began. The SQL is what the importer passes in, as constants, and <see cref="Rows"/> refuses anything that is not a SELECT.
/// </summary>
/// <remarks>
/// Where the server can (MySQL) the transaction is also read-only, so the server refuses a write. TiDB can not: it accepts that
/// only as a no-op, so <see cref="ServerEnforcesReadOnly"/> is false there, and what keeps the old database safe is the SELECT-only code and a
/// login that can only read.
/// </remarks>
public sealed class SourceDatabase : IDisposable
{
    private readonly MySqlConnection _connection;
    private readonly MySqlTransaction _transaction;

    public SourceDatabase(string connectionString)
    {
        // Times are read as the UTC they were written in, whatever time zone this machine has
        var builder = new MySqlConnectionStringBuilder(connectionString) { DateTimeKind = MySqlDateTimeKind.Utc };
        _connection = new MySqlConnection(builder.ConnectionString);
        _connection.Open();
        ServerEnforcesReadOnly = TryReadOnly();
        _transaction = _connection.BeginTransaction(IsolationLevel.RepeatableRead);
    }

    public bool ServerEnforcesReadOnly { get; }

    private bool TryReadOnly()
    {
        try
        {
            using var set = new MySqlCommand("SET SESSION TRANSACTION READ ONLY", _connection);
            set.ExecuteNonQuery();
            using var check = new MySqlCommand("SELECT @@session.transaction_read_only", _connection);
            return Convert.ToInt32(check.ExecuteScalar()) == 1;
        }
        catch (MySqlException)
        {
            return false;
        }
    }

    /// <summary>Every row the SELECT gives.</summary>
    public List<SourceRow> Rows(string select)
    {
        if (!select.StartsWith("SELECT ", StringComparison.Ordinal))
        {
            throw new InvalidOperationException("Only SELECT is run on the old database.");
        }

        try
        {
            using var command = new MySqlCommand(select, _connection, _transaction);
            using var reader = command.ExecuteReader();
            var rows = new List<SourceRow>();
            while (reader.Read())
            {
                rows.Add(new SourceRow(Enumerable.Range(0, reader.FieldCount).ToDictionary(reader.GetName, i => reader.IsDBNull(i) ? null : reader.GetValue(i))));
            }

            return rows;
        }
        catch (MySqlException e)
        {
            var table = select.Split(" FROM ")[1].Split(' ')[0];
            throw new InvalidOperationException($"The old database could not be read ({table}): error {e.Number}. Is it the old BookASpace database?", e);
        }
    }

    public void Dispose()
    {
        _transaction.Rollback();
        _connection.Dispose();
    }
}
