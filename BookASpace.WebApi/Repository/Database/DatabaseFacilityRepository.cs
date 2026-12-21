using System.Linq.Expressions;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Entities;
using SqlSugar;
using Facility = BookASpace.WebApi.Entities.Facility;

namespace BookASpace.WebApi.Repository.Database;

/// <summary>
/// Facilities from the tenant's, with the teams that can book them as their scope.
/// </summary>
public class DatabaseFacilityRepository(ISqlSugarClient sql, DefaultTenant tenant) : IFacilityRepository
{
    public async Task<List<Facility>> GetListAsync(CancellationToken cancellationToken = default)
    {
        var tenantId = await tenant.GetIdAsync(cancellationToken);
        var facilities = await sql.Queryable<Data.Entities.Facility>()
            .Where(f => f.TenantId == tenantId)
            .OrderBy(f => f.Name)
            .ToListAsync(cancellationToken);
        var teams = (await sql.Queryable<Data.Entities.Team>().Where(u => u.TenantId == tenantId).ToListAsync(cancellationToken))
            .ToDictionary(u => u.Id, u => u.Name);
        var access = (await sql.Queryable<FacilityTeam, Data.Entities.Facility>((a, f) => a.FacilityId == f.Id).Where((a, f) => f.TenantId == tenantId).Select((a, f) => a).ToListAsync(cancellationToken))
            .ToLookup(a => a.FacilityId, a => teams.GetValueOrDefault(a.TeamId));

        return facilities.Select(f => ToFacility(f, access[f.Id].OfType<string>().Order().ToList())).ToList();
    }

    public async Task<Facility?> FindAsync(Expression<Func<Facility, bool>> predicate, CancellationToken cancellationToken = default) =>
        (await GetListAsync(cancellationToken)).SingleOrDefault(predicate.Compile());

    public async Task<Facility> GetAsync(Expression<Func<Facility, bool>> predicate, CancellationToken cancellationToken = default) =>
        (await GetListAsync(cancellationToken)).Single(predicate.Compile());

    public Task<Facility> InsertAsync(Facility entity, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    public Task<Facility> UpdateAsync(Facility entity, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    public Task DeleteAsync(Expression<Func<Facility, bool>> predicate, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    /// <summary>
    /// A facility that nobody can book has no scope at all, which is different to one whose scope is
    /// empty, and is how the API has always told them apart.
    /// </summary>
    private static Facility ToFacility(Data.Entities.Facility facility, List<string> teamNames) =>
        new()
        {
            Name = facility.Name,
            Category = facility.Category,
            Scope = facility.IsAvailableToAll ? ["All"] : teamNames.Count > 0 ? teamNames : null,
        };
}
