using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Teams.Get;

/// <summary>The teams of the organization, which every member can see, as they are what people are asked to pick from.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, TeamRepository teams) : EndpointWithoutRequest<List<TeamResponse>>
{
    public override void Configure()
    {
        Get("/t/{slug}/teams");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var list = await teams.ListAsync(tenantId, ct);
        await Send.OkAsync(list.Select(TeamResponse.From).ToList(), ct);
    }
}
