using BookASpace.WebApi.Data.Entities;
using SqlSugar;
using DataBooking = BookASpace.WebApi.Data.Entities.Booking;

namespace BookASpace.WebApi.Data.Repositories;

public sealed class TeamRepository(ISqlSugarClient sql)
{
    public Task<List<Team>> ListAsync(Guid tenantId, CancellationToken ct) =>
        sql.Queryable<Team>().Where(t => t.TenantId == tenantId).OrderBy(t => t.Name).ToListAsync(ct);

    /// <summary>The teams of all of the organizations, by ID.</summary>
    public async Task<Dictionary<Guid, Team>> ListOfAsync(IReadOnlyCollection<Guid> tenantIds, CancellationToken ct)
    {
        if (tenantIds.Count == 0)
        {
            return [];
        }

        var wanted = tenantIds.ToList();
        return (await sql.Queryable<Team>().Where(t => wanted.Contains(t.TenantId)).ToListAsync(ct)).ToDictionary(t => t.Id);
    }

    public Task<Team?> FindAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<Team>().FirstAsync(t => t.Id == id && t.TenantId == tenantId, ct)!;

    /// <summary>As <see cref="FindAsync"/>, locking the row until the transaction ends.</summary>
    public Task<Team?> FindLockedAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<Team>().Where(t => t.Id == id && t.TenantId == tenantId).TranLock(DbLockType.Wait).FirstAsync(ct)!;

    /// <summary>Whether the team is one of the organization's, or there is none.</summary>
    public async Task<bool> ExistsAsync(Guid tenantId, Guid? id, CancellationToken ct)
    {
        if (id is not { } teamId)
        {
            return true;
        }

        return await sql.Queryable<Team>().AnyAsync(t => t.Id == teamId && t.TenantId == tenantId, ct);
    }

    /// <summary>Whether all of them are the organization's own.</summary>
    public async Task<bool> AllExistAsync(Guid tenantId, IReadOnlyCollection<Guid> ids, CancellationToken ct)
    {
        if (ids.Count == 0)
        {
            return true;
        }

        var wanted = ids.ToList();
        return await sql.Queryable<Team>().Where(t => t.TenantId == tenantId && wanted.Contains(t.Id)).CountAsync(ct) == wanted.Count;
    }

    /// <summary>Whether people who haven't left are in it, or bookings were made for it.</summary>
    public async Task<bool> IsInUseAsync(Guid tenantId, Guid id, CancellationToken ct)
    {
        var removed = MemberStatus.Removed;
        return await sql.Queryable<TenantMember>().AnyAsync(m => m.TenantId == tenantId && m.TeamId == id && m.Status != removed, ct)
            || await sql.Queryable<DataBooking>().AnyAsync(b => b.TenantId == tenantId && b.TeamId == id, ct);
    }

    public Task AddAsync(Team team, CancellationToken ct) => sql.Insertable(team).ExecuteCommandAsync(ct);

    public Task RenameAsync(Guid tenantId, Guid id, string name, CancellationToken ct) =>
        sql.Updateable<Team>().SetColumns(t => new Team { Name = name }).Where(t => t.Id == id && t.TenantId == tenantId).ExecuteCommandAsync(ct);

    /// <summary>The database takes the team away from the members, bookings and facilities that have it.</summary>
    public Task DeleteAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Deleteable<Team>().Where(t => t.Id == id && t.TenantId == tenantId).ExecuteCommandAsync(ct);
}
