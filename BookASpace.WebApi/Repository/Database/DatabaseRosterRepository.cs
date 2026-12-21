using System.Linq.Expressions;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Entities;
using SqlSugar;
using Roster = BookASpace.WebApi.Entities.Roster;

namespace BookASpace.WebApi.Repository.Database;

public class DatabaseRosterRepository(ISqlSugarClient sql, DefaultTenant tenant) : IRosterRepository
{
    public async Task<List<Roster>> GetListAsync(CancellationToken cancellationToken = default)
    {
        var tenantId = await tenant.GetIdAsync(cancellationToken);
        var entries = await sql.Queryable<RosterEntry>()
            .Where(e => e.TenantId == tenantId)
            .OrderBy(e => e.Name)
            .ToListAsync(cancellationToken);

        return entries
            .Select(e => new Roster { Name = e.Name, TeamName = e.TeamName, Phone = PhoneNumbers.ToApi(e.Phone) })
            .ToList();
    }

    public async Task<Roster?> FindAsync(Expression<Func<Roster, bool>> predicate, CancellationToken cancellationToken = default) =>
        (await GetListAsync(cancellationToken)).SingleOrDefault(predicate.Compile());

    public async Task<Roster> GetAsync(Expression<Func<Roster, bool>> predicate, CancellationToken cancellationToken = default) =>
        (await GetListAsync(cancellationToken)).Single(predicate.Compile());

    public Task<Roster> InsertAsync(Roster entity, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    public Task<Roster> UpdateAsync(Roster entity, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    public Task DeleteAsync(Expression<Func<Roster, bool>> predicate, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();
}
