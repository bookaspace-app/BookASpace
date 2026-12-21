using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.Get;

/// <summary>Every facility of the organization and who can book it, for its admins to manage.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql) : EndpointWithoutRequest<List<FacilityResponse>>
{
    public override void Configure()
    {
        Get("/t/{slug}/Facilities");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var facilities = await sql.Queryable<DataFacility>().Where(f => f.TenantId == tenantId).OrderBy(f => f.Name).ToListAsync(ct);
        var access = (await sql.Queryable<FacilityTeamAccess>().Where(a => a.TenantId == tenantId).ToListAsync(ct))
            .ToLookup(a => a.FacilityId, a => a.TeamId);

        await Send.OkAsync(facilities.Select(f => FacilityResponse.From(f, access[f.Id])).ToList(), ct);
    }
}
