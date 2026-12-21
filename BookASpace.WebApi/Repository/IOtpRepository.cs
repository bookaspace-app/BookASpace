using System.Linq.Expressions;
using BookASpace.WebApi.Entities;

namespace BookASpace.WebApi.Repository;

public interface IOtpRepository
{
    public Task<Otp?> FindAsync(Expression<Func<Otp, bool>> predicate, CancellationToken cancellationToken = default);

    public Task<Otp> InsertAsync(Otp entity, CancellationToken cancellationToken = default);

    public Task<Otp> UpdateAsync(Otp entity, CancellationToken cancellationToken = default);

    public Task DeleteAsync(Expression<Func<Otp, bool>> predicate, CancellationToken cancellationToken = default);
}
