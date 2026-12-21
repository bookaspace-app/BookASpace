using BookASpace.WebApi.Entities;

namespace BookASpace.WebApi.Repository;

public interface IRosterRepository
{
    public Task<List<Roster>> GetListAsync(CancellationToken cancellationToken = default);
}
