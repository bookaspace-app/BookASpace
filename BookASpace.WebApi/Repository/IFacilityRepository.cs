using System.Linq.Expressions;
using BookASpace.WebApi.Entities;

namespace BookASpace.WebApi.Repository;

public interface IFacilityRepository
{
    public Task<List<Facility>> GetListAsync(CancellationToken cancellationToken = default);

    public Task<Facility?> FindAsync(Expression<Func<Facility, bool>> predicate, CancellationToken cancellationToken = default);

    public Task<Facility> GetAsync(Expression<Func<Facility, bool>> predicate, CancellationToken cancellationToken = default);
}
