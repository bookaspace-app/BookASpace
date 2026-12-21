using BookASpace.WebApi.Data.Entities;
using SqlSugar;

namespace BookASpace.WebApi.Tenancy;

/// <summary>
/// Writes down what admins do, for the organization's admins to look at. It is written where the thing is done, in the same
/// transaction if there is one, so that what is shown is what happened. The summary is in words and has no name of a person in it.
/// </summary>
public sealed class AuditLog(ISqlSugarClient sql)
{
    public Task WriteAsync(Guid tenantId, Guid? actorMemberId, string action, string summary, string? targetType, Guid? targetId, CancellationToken ct) =>
        sql.Insertable(
                new AuditEntry
                {
                    Id = Guid.NewGuid(),
                    TenantId = tenantId,
                    ActorMemberId = actorMemberId,
                    Action = action,
                    TargetType = targetType,
                    TargetId = targetId,
                    Summary = summary.Length > 500 ? summary[..500] : summary,
                    OccurredAt = DateTimeOffset.UtcNow,
                }
            )
            .ExecuteCommandAsync(ct);

    /// <summary>The latest first, those before <paramref name="before"/> if given.</summary>
    public Task<List<AuditEntry>> ListLatestAsync(Guid tenantId, DateTimeOffset? before, int limit, CancellationToken ct) =>
        sql.Queryable<AuditEntry>()
            .Where(e => e.TenantId == tenantId)
            .WhereIF(before is not null, e => e.OccurredAt < before)
            .OrderByDescending(e => e.OccurredAt)
            .Take(limit)
            .ToListAsync(ct);

    /// <summary>All of it, the earliest first.</summary>
    public Task<List<AuditEntry>> ListAsync(Guid tenantId, CancellationToken ct) =>
        sql.Queryable<AuditEntry>().Where(e => e.TenantId == tenantId).OrderBy(e => e.OccurredAt).ToListAsync(ct);
}
