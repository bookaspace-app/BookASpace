using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.Get;

/// <summary>Every facility of the organization and who can book it, for its admins to manage.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, FacilityRepository facilities) : EndpointWithoutRequest<List<FacilityResponse>>
{
    public override void Configure()
    {
        Get("/t/{slug}/facilities");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var list = await facilities.ListAsync(tenantId, ct);
        var access = await facilities.TeamAccessAsync(tenantId, ct);

        await Send.OkAsync(list.Select(f => FacilityResponse.From(f, access[f.Id])).ToList(), ct);
    }
}
