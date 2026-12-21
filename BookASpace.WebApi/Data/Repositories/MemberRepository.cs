using BookASpace.WebApi.Data.Entities;
using SqlSugar;

namespace BookASpace.WebApi.Data.Repositories;

public sealed class MemberRepository(ISqlSugarClient sql)
{
    /// <summary>Everyone in the organization by name, those who have left only if asked for.</summary>
    public Task<List<TenantMember>> ListAsync(Guid tenantId, bool includeRemoved, CancellationToken ct)
    {
        var removed = MemberStatus.Removed;
        return sql.Queryable<TenantMember>()
            .Where(m => m.TenantId == tenantId && (includeRemoved || m.Status != removed))
            .OrderBy(m => m.DisplayName)
            .ToListAsync(ct);
    }

    /// <summary>Everyone who ever was in the organization, by ID: what they booked is still theirs.</summary>
    public async Task<Dictionary<Guid, TenantMember>> ByIdAsync(Guid tenantId, CancellationToken ct) =>
        (await sql.Queryable<TenantMember>().Where(m => m.TenantId == tenantId).ToListAsync(ct)).ToDictionary(m => m.Id);

    public async Task<Dictionary<Guid, string>> NamesAsync(Guid tenantId, IReadOnlyCollection<Guid> ids, CancellationToken ct)
    {
        if (ids.Count == 0)
        {
            return [];
        }

        var wanted = ids.ToList();
        return (await sql.Queryable<TenantMember>().Where(m => m.TenantId == tenantId && wanted.Contains(m.Id)).Select(m => new { m.Id, m.DisplayName }).ToListAsync(ct)).ToDictionary(m => m.Id, m => m.DisplayName);
    }

    public Task<TenantMember?> FindAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<TenantMember>().FirstAsync(m => m.Id == id && m.TenantId == tenantId, ct)!;

    /// <summary>As <see cref="FindAsync"/>, locking the row until the transaction ends.</summary>
    public Task<TenantMember?> FindLockedAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<TenantMember>().Where(m => m.Id == id && m.TenantId == tenantId).TranLock(DbLockType.Wait).FirstAsync(ct)!;

    public Task<TenantMember?> FindOfAccountAsync(Guid tenantId, Guid accountId, CancellationToken ct) =>
        sql.Queryable<TenantMember>().FirstAsync(m => m.TenantId == tenantId && m.AccountId == accountId, ct)!;

    /// <summary>The account's places in organizations, those they were removed from only if asked for.</summary>
    public Task<List<TenantMember>> ListOfAccountAsync(Guid accountId, bool includeRemoved, CancellationToken ct)
    {
        var removed = MemberStatus.Removed;
        return sql.Queryable<TenantMember>().Where(m => m.AccountId == accountId && (includeRemoved || m.Status != removed)).ToListAsync(ct);
    }

    /// <summary>The active admins, read so that no other change can be made to them until the transaction ends.</summary>
    public Task<List<TenantMember>> LockActiveAdminsAsync(Guid tenantId, CancellationToken ct)
    {
        var admin = MemberRole.Admin;
        var active = MemberStatus.Active;
        return sql.Queryable<TenantMember>().Where(m => m.TenantId == tenantId && m.Role == admin && m.Status == active).TranLock(DbLockType.Wait).ToListAsync(ct);
    }

    public Task AddAsync(TenantMember member, CancellationToken ct) => sql.Insertable(member).ExecuteCommandAsync(ct);

    public Task RenameAsync(Guid tenantId, Guid id, string displayName, CancellationToken ct) =>
        sql.Updateable<TenantMember>().SetColumns(m => new TenantMember { DisplayName = displayName }).Where(m => m.Id == id && m.TenantId == tenantId).ExecuteCommandAsync(ct);

    public Task UpdateAsync(Guid tenantId, Guid id, string displayName, string? phone, Guid? teamId, MemberRole role, NotificationScope scope, MemberStatus status, CancellationToken ct) =>
        sql.Updateable<TenantMember>()
            .SetColumns(m => new TenantMember
            {
                DisplayName = displayName,
                Phone = phone,
                TeamId = teamId,
                Role = role,
                NotificationScope = scope,
                Status = status,
            })
            .Where(m => m.Id == id && m.TenantId == tenantId)
            .ExecuteCommandAsync(ct);
}
