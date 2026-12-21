using BookASpace.WebApi.Data.Entities;
using SqlSugar;
using DataBooking = BookASpace.WebApi.Data.Entities.Booking;

namespace BookASpace.WebApi.Data.Repositories;

/// <summary>Facilities, and the teams that can book each one when it is not open to everyone.</summary>
public sealed class FacilityRepository(ISqlSugarClient sql)
{
    public Task<List<Facility>> ListAsync(Guid tenantId, CancellationToken ct) =>
        sql.Queryable<Facility>().Where(f => f.TenantId == tenantId).OrderBy(f => f.Name).ToListAsync(ct);

    public Task<Facility?> FindAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<Facility>().FirstAsync(f => f.Id == id && f.TenantId == tenantId, ct)!;

    /// <summary>In the order they are picked from: by category, then name.</summary>
    public Task<List<Facility>> ListByCategoryAsync(Guid tenantId, CancellationToken ct) =>
        sql.Queryable<Facility>().Where(f => f.TenantId == tenantId).OrderBy(f => f.Category).OrderBy(f => f.Name).ToListAsync(ct);

    /// <summary>The facilities of all of the organizations, by ID.</summary>
    public async Task<Dictionary<Guid, Facility>> ListOfAsync(IReadOnlyCollection<Guid> tenantIds, CancellationToken ct)
    {
        if (tenantIds.Count == 0)
        {
            return [];
        }

        var wanted = tenantIds.ToList();
        return (await sql.Queryable<Facility>().Where(f => wanted.Contains(f.TenantId)).ToListAsync(ct)).ToDictionary(f => f.Id);
    }

    /// <summary>For each facility of the organization, the teams that can book it.</summary>
    public async Task<ILookup<Guid, Guid>> TeamAccessAsync(Guid tenantId, CancellationToken ct) =>
        (
            await sql.Queryable<FacilityTeam, Facility>((a, f) => a.FacilityId == f.Id)
                .Where((a, f) => f.TenantId == tenantId)
                .Select((a, f) => a)
                .ToListAsync(ct)
        ).ToLookup(a => a.FacilityId, a => a.TeamId);

    /// <summary>The facility, locked until the transaction ends the way it is when somebody books it, so a change and a booking are one after the other.</summary>
    public Task<Facility?> FindLockedAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Queryable<Facility>().Where(f => f.Id == id && f.TenantId == tenantId).TranLock(DbLockType.Wait).FirstAsync(ct)!;

    /// <summary>Whether anything was ever booked on it, read with a lock, so that a booking made at the moment it is deleted is either seen here or finds it gone.</summary>
    public async Task<bool> HasBookingsLockedAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        (await sql.Queryable<DataBooking>().Where(b => b.TenantId == tenantId && b.FacilityId == id).Select(b => b.Id).TranLock(DbLockType.Wait).Take(1).ToListAsync(ct)).Count > 0;

    public async Task AddAsync(Facility facility, IReadOnlyCollection<Guid> teamIds, CancellationToken ct)
    {
        await sql.Insertable(facility).ExecuteCommandAsync(ct);
        await SetTeamsAsync(facility.Id, teamIds, ct);
    }

    /// <summary>Replaces what it is called, how it is grouped and which teams can book it.</summary>
    public async Task UpdateAsync(Guid tenantId, Guid id, string name, string? category, bool isAvailableToAll, IReadOnlyCollection<Guid> teamIds, CancellationToken ct)
    {
        await sql.Updateable<Facility>()
            .SetColumns(f => new Facility { Name = name, Category = category, IsAvailableToAll = isAvailableToAll })
            .Where(f => f.Id == id && f.TenantId == tenantId)
            .ExecuteCommandAsync(ct);
        await sql.Deleteable<FacilityTeam>().Where(a => a.FacilityId == id).ExecuteCommandAsync(ct);
        await SetTeamsAsync(id, teamIds, ct);
    }

    /// <summary>The database takes away the teams that could book it.</summary>
    public Task DeleteAsync(Guid tenantId, Guid id, CancellationToken ct) =>
        sql.Deleteable<Facility>().Where(f => f.Id == id && f.TenantId == tenantId).ExecuteCommandAsync(ct);

    private async Task SetTeamsAsync(Guid facilityId, IReadOnlyCollection<Guid> teamIds, CancellationToken ct)
    {
        if (teamIds.Count > 0)
        {
            await sql.Insertable(teamIds.Select(teamId => new FacilityTeam { FacilityId = facilityId, TeamId = teamId }).ToList()).ExecuteCommandAsync(ct);
        }
    }
}
