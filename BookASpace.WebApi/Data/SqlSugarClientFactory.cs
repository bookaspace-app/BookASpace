using BookASpace.WebApi.Telemetry;
using System.Reflection;
using System.Text.RegularExpressions;
using MySqlConnector;
using SqlSugar;

namespace BookASpace.WebApi.Data;

/// <summary>
/// Creates the SqlSugar client used by the API and the database migrator.
/// </summary>
/// <remarks>
/// The client is a singleton <see cref="SqlSugar.SqlSugarScope"/>, which is safe across requests. Hosted
/// services are not requests: they must go through <see cref="SqlSugarContext"/> or they share one connection.
/// <para>
/// Adapted from GeeksHacking/portal. MySQL and TiDB <c>DATETIME</c> columns do not store an offset.
/// Out of the box SqlSugar writes the wall-clock part of whatever offset a <see cref="DateTimeOffset"/>
/// carries and reads values back in the server's local time zone, so the stored instant would depend
/// on the caller and on the <c>TZ</c> of the host. Every <see cref="DateTimeOffset"/> is therefore
/// converted to UTC before it is written, and every stored value is read back as UTC.
/// </para>
/// </remarks>
public static class SqlSugarClientFactory
{
    /// <param name="stampUpdatedAt">Whether every update sets <c>updated_at</c>. The importer turns it off, as it copies the time the old row had.</param>
    public static SqlSugarScope Create(string connectionString, bool stampUpdatedAt = true)
    {
        var config = new ConnectionConfig
        {
            DbType = DbType.MySql,
            ConnectionString = WithUtcDateTimeKind(connectionString),
            IsAutoCloseConnection = true,
            // Enums are VARCHAR names. Here only for the values that SqlSugar writes into the text of a statement, such as
            // the ones in a Contains; ConfigureColumn does the same for the ones it sends as parameters
            MoreSettings = new ConnMoreSettings { IsAutoRemoveDataCache = true, TableEnumIsString = true },
            ConfigureExternalServices = new ConfigureExternalServices { EntityService = ConfigureColumn },
        };

        return new SqlSugarScope(config, db => ConfigureUtcDateTimes(db, stampUpdatedAt));
    }

    /// <summary>
    /// The tables are named with <c>[SugarTable]</c>, since their plurals have no rule. The columns are the snake case of the
    /// property, unless <c>[SugarColumn(ColumnName = ...)]</c> says otherwise, and enums are stored by name.
    /// </summary>
    private static void ConfigureColumn(PropertyInfo property, EntityColumnInfo column)
    {
        if (column.DbColumnName == property.Name)
        {
            column.DbColumnName = UtilMethods.ToUnderLine(property.Name);
        }

        if ((Nullable.GetUnderlyingType(property.PropertyType) ?? property.PropertyType).IsEnum)
        {
            column.SqlParameterDbType = typeof(SqlSugar.DbConvert.EnumToStringConvert);
        }
    }

    /// <summary>
    /// Makes MySqlConnector return <c>datetime</c> values as <see cref="DateTimeKind.Utc"/>, which SqlSugar
    /// then materializes as <see cref="DateTimeOffset"/> values with a zero offset instead of the host's
    /// local offset.
    /// </summary>
    public static string WithUtcDateTimeKind(string connectionString)
    {
        return new MySqlConnectionStringBuilder(connectionString)
        {
            DateTimeKind = MySqlDateTimeKind.Utc,
        }.ConnectionString;
    }

    private static void ConfigureUtcDateTimes(SqlSugarClient db, bool stampUpdatedAt)
    {
        // Parameterized SQL, including values captured in Where/SetColumns expressions
        db.Aop.OnExecutingChangeSql = (sql, parameters) =>
        {
            foreach (var parameter in parameters ?? [])
            {
                parameter.Value = ToUtc(parameter.Value);
            }

            return new KeyValuePair<string, SugarParameter[]>(stampUpdatedAt ? StampUpdatedAt(sql) : sql, parameters!);
        };

        // How long each statement takes, and which fail: the first thing to look at when it is slow
        db.Aop.OnLogExecuted = (sql, _) => BookASpaceMetrics.QueryDuration.Record(db.Ado.SqlExecutionTime.TotalSeconds, new KeyValuePair<string, object?>("operation", OperationOf(sql)));
        db.Aop.OnError = exception => BookASpaceMetrics.QueryErrors.Add(1, new KeyValuePair<string, object?>("operation", OperationOf(exception.Sql)));

        // Insertable/Updateable/Storageable entities. Batched statements inline their values into the SQL
        // text instead of using parameters, so the entity values themselves have to be normalized
        db.Aop.DataExecuting = (value, entityInfo) =>
        {
            if (stampUpdatedAt && entityInfo is { OperationType: DataFilterType.UpdateByObject, PropertyName: "UpdatedAt" })
            {
                entityInfo.SetValue(DateTimeOffset.UtcNow);
            }
            else if (value is DateTimeOffset { Offset.Ticks: not 0 } dateTimeOffset)
            {
                entityInfo.SetValue(dateTimeOffset.ToUniversalTime());
            }
        };
    }

    private static readonly Regex UpdateStatement = new(@"^\s*UPDATE\s+`(?<table>\w+)`\s+SET\b", RegexOptions.Compiled | RegexOptions.IgnoreCase);

    /// <summary>The tables whose entity has an <c>UpdatedAt</c>.</summary>
    private static readonly HashSet<string> TablesWithUpdatedAt = typeof(SqlSugarClientFactory)
        .Assembly.GetTypes()
        .Where(type => type.GetProperty("UpdatedAt") is not null && type.GetCustomAttribute<SugarTable>() is not null)
        .Select(type => type.GetCustomAttribute<SugarTable>()!.TableName)
        .ToHashSet();

    /// <summary>
    /// Makes every update of a row that has an <c>updated_at</c> set it, so no caller has to remember to. It is done on the
    /// statement because <c>SetColumns</c> does not go through <c>DataExecuting</c>.
    /// </summary>
    private static string StampUpdatedAt(string sql) =>
        UpdateStatement.Match(sql) is { Success: true } match
        && TablesWithUpdatedAt.Contains(match.Groups["table"].Value)
        && !sql.Contains("`updated_at`", StringComparison.Ordinal)
            ? sql.Insert(match.Length, " `updated_at` = UTC_TIMESTAMP(6),")
            : sql;

    /// <summary>What a statement does, which is few enough values to tag by: never the statement, which has what people typed in it.</summary>
    internal static string OperationOf(string? sql)
    {
        var text = sql?.TrimStart() ?? string.Empty;
        var end = text.IndexOfAny([' ', '\n', '\r', '\t']);
        var word = (end < 0 ? text : text[..end]).ToLowerInvariant();
        return word is "select" or "insert" or "update" or "delete" or "begin" or "commit" or "rollback" ? word : "other";
    }

    private static object? ToUtc(object? value)
    {
        return value switch
        {
            DateTimeOffset dateTimeOffset => dateTimeOffset.ToUniversalTime(),
            DateTime { Kind: DateTimeKind.Local } dateTime => dateTime.ToUniversalTime(),
            _ => value,
        };
    }
}
