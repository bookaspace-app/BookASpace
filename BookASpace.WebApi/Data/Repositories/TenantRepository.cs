using BookASpace.WebApi.Data.Entities;
using SqlSugar;

namespace BookASpace.WebApi.Data.Repositories;

/// <summary>The organizations. What is shared by the tenant's other parts is in their own repositories.</summary>
public sealed class TenantRepository(ISqlSugarClient sql)
{
    public Task<Tenant?> FindAsync(Guid id, CancellationToken ct) => sql.Queryable<Tenant>().FirstAsync(t => t.Id == id, ct)!;

    public Task<Tenant?> FindBySlugAsync(string slug, CancellationToken ct) => sql.Queryable<Tenant>().FirstAsync(t => t.Slug == slug, ct)!;

    /// <summary>As <see cref="FindBySlugAsync"/>, locking the row until the transaction ends.</summary>
    public Task<Tenant?> FindBySlugLockedAsync(string slug, CancellationToken ct) =>
        sql.Queryable<Tenant>().Where(t => t.Slug == slug).TranLock(DbLockType.Wait).FirstAsync(ct)!;

    public Task<Tenant?> FindActiveAsync(Guid id, CancellationToken ct) =>
        sql.Queryable<Tenant>().FirstAsync(t => t.Id == id && t.Status == TenantStatus.Active, ct)!;

    public async Task<Dictionary<Guid, Tenant>> ListAsync(IReadOnlyCollection<Guid> ids, CancellationToken ct)
    {
        if (ids.Count == 0)
        {
            return [];
        }

        var wanted = ids.ToList();
        return (await sql.Queryable<Tenant>().Where(t => wanted.Contains(t.Id)).ToListAsync(ct)).ToDictionary(t => t.Id);
    }

    /// <summary>
    /// How many organizations the account made. Counting them is only right if nobody else is making one for the account at
    /// the same moment, so the account is locked first, and they are read with a locking read, as a plain one would see how
    /// things were when the transaction began. Call it inside a transaction.
    /// </summary>
    public async Task<int> CountMadeByLockedAsync(Guid accountId, CancellationToken ct)
    {
        await sql.Queryable<UserAccount>().Where(a => a.Id == accountId).TranLock(DbLockType.Wait).FirstAsync(ct);
        return (await sql.Queryable<Tenant>().Where(t => t.CreatedByAccountId == accountId).Select(t => t.Id).TranLock(DbLockType.Wait).ToListAsync(ct)).Count;
    }

    public Task AddAsync(Tenant tenant, CancellationToken ct) => sql.Insertable(tenant).ExecuteCommandAsync(ct);

    public Task UpdateSettingsAsync(Guid id, string name, string timeZone, string defaultCountryCode, int slotMinutes, bool requiresApproval, bool isClaimingEnabled, CancellationToken ct) =>
        sql.Updateable<Tenant>()
            .SetColumns(t => new Tenant
            {
                Name = name,
                TimeZone = timeZone,
                DefaultCountryCode = defaultCountryCode,
                SlotMinutes = slotMinutes,
                RequiresApproval = requiresApproval,
                IsClaimingEnabled = isClaimingEnabled,
            })
            .Where(t => t.Id == id)
            .ExecuteCommandAsync(ct);
}
