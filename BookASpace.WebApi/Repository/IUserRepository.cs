using System.Linq.Expressions;
using BookASpace.WebApi.Entities;

namespace BookASpace.WebApi.Repository;

public interface IUserRepository
{
    public Task<List<User>> GetListAsync(CancellationToken cancellationToken = default);

    public Task<User?> FindAsync(Expression<Func<User, bool>> predicate, CancellationToken cancellationToken = default);

    public Task<User> GetAsync(Expression<Func<User, bool>> predicate, CancellationToken cancellationToken = default);

    /// <summary>Saves what the API changes about a user.</summary>
    public Task<User> UpdateAsync(User entity, CancellationToken cancellationToken = default);

    /// <summary>
    /// Users by phone number, for looking up the users behind many bookings at once.
    /// </summary>
    public Task<Dictionary<string, User>> GetByPhoneAsync(CancellationToken cancellationToken = default);
}
