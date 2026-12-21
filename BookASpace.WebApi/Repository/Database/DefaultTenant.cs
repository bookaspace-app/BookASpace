using BookASpace.WebApi.Data.Entities;
using SqlSugar;

namespace BookASpace.WebApi.Repository.Database;

/// <summary>
/// The one tenant the API serves until tenants are told apart by the request, set by
/// <c>Storage:TenantSlug</c>.
/// </summary>
public sealed class DefaultTenant(ISqlSugarClient sql, IConfiguration configuration)
{
    private Tenant? _tenant;

    public string Slug =>
        configuration["Storage:TenantSlug"] is { Length: > 0 } slug
            ? slug
            : throw new InvalidOperationException("Storage:TenantSlug is required for the phone number sign-in: the slug of the organization it is for.");

    public async Task<Guid> GetIdAsync(CancellationToken cancellationToken = default) =>
        (await GetAsync(cancellationToken)).Id;

    public async Task<Tenant> GetAsync(CancellationToken cancellationToken = default)
    {
        if (_tenant is { } cached)
        {
            return cached;
        }

        var slug = Slug;
        var tenant = await sql.Queryable<Tenant>().FirstAsync(t => t.Slug == slug, cancellationToken);
        if (tenant is null)
        {
            throw new InvalidOperationException(
                $"There is no tenant with the slug '{slug}'. Set Storage:TenantSlug to the organization the phone number sign-in is for."
            );
        }

        _tenant = tenant;
        return tenant;
    }
}
