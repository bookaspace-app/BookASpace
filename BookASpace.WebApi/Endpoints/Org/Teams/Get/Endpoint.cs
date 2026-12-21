using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataTeam = BookASpace.WebApi.Data.Entities.Team;

namespace BookASpace.WebApi.Endpoints.Org.Teams.Get;

/// <summary>The teams of the organization, which every member can see, as they are what people are asked to pick from.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql) : EndpointWithoutRequest<List<TeamResponse>>
{
    public override void Configure()
    {
        Get("/t/{slug}/Teams");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var teams = await sql.Queryable<DataTeam>().Where(u => u.TenantId == tenantId).OrderBy(u => u.Name).ToListAsync(ct);
        await Send.OkAsync(teams.Select(TeamResponse.From).ToList(), ct);
    }
}
