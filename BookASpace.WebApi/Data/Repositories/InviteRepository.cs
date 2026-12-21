using BookASpace.WebApi.Data.Entities;
using SqlSugar;

namespace BookASpace.WebApi.Data.Repositories;

public sealed class InviteRepository(ISqlSugarClient sql)
{
    /// <summary>The latest ones first.</summary>
    public Task<List<TenantInvite>> ListLatestAsync(Guid tenantId, int count, CancellationToken ct) =>
        sql.Queryable<TenantInvite>().Where(i => i.TenantId == tenantId).OrderByDescending(i => i.CreatedAt).Take(count).ToListAsync(ct);

    /// <summary>All of them, the earliest first.</summary>
    public Task<List<TenantInvite>> ListAsync(Guid tenantId, CancellationToken ct) =>
        sql.Queryable<TenantInvite>().Where(i => i.TenantId == tenantId).OrderBy(i => i.CreatedAt).ToListAsync(ct);

    public Task<int> CountActiveAsync(Guid tenantId, DateTimeOffset now, CancellationToken ct) =>
        sql.Queryable<TenantInvite>().CountAsync(i => i.TenantId == tenantId && i.RevokedAt == null && i.ExpiresAt > now && i.Uses < i.MaxUses, ct);

    public Task<TenantInvite?> FindByTokenHashAsync(string tokenHash, CancellationToken ct) =>
        sql.Queryable<TenantInvite>().FirstAsync(i => i.TokenHash == tokenHash, ct)!;

    /// <summary>The invite with the token, if it can still be used.</summary>
    public Task<TenantInvite?> FindUsableByTokenHashAsync(string tokenHash, DateTimeOffset now, CancellationToken ct) =>
        sql.Queryable<TenantInvite>().FirstAsync(i => i.TokenHash == tokenHash && i.RevokedAt == null && i.ExpiresAt > now && i.Uses < i.MaxUses, ct)!;

    public Task<bool> ExistsAsync(Guid tenantId, Guid id, CancellationToken ct) => sql.Queryable<TenantInvite>().AnyAsync(i => i.Id == id && i.TenantId == tenantId, ct);

    public Task AddAsync(TenantInvite invite, CancellationToken ct) => sql.Insertable(invite).ExecuteCommandAsync(ct);

    /// <summary>
    /// Takes a use, in the same statement that checks there is one left, so however many are joining at the same moment, no
    /// more than the invite allows get in. Whether there was one.
    /// </summary>
    public async Task<bool> TryUseAsync(Guid id, DateTimeOffset now, CancellationToken ct) =>
        await sql.Updateable<TenantInvite>()
            .SetColumns(i => new TenantInvite { Uses = i.Uses + 1 })
            .Where(i => i.Id == id && i.RevokedAt == null && i.ExpiresAt > now && i.Uses < i.MaxUses)
            .ExecuteCommandAsync(ct)
        > 0;

    /// <summary>Whether it was stopped now. One that is already revoked keeps the time it was.</summary>
    public async Task<bool> RevokeAsync(Guid tenantId, Guid id, DateTimeOffset now, CancellationToken ct) =>
        await sql.Updateable<TenantInvite>().SetColumns(i => new TenantInvite { RevokedAt = now }).Where(i => i.Id == id && i.TenantId == tenantId && i.RevokedAt == null).ExecuteCommandAsync(ct) > 0;
}
