using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Tenancy;
using DataTeam = BookASpace.WebApi.Data.Entities.Team;

namespace BookASpace.WebApi.Endpoints.Org.Teams.Post;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, TeamRepository teams, TenantQuotas quotas, AuditLog audit) : Endpoint<Request, TeamResponse>
{
    public override void Configure()
    {
        Post("/t/{slug}/teams");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        if (await quotas.CheckTeamAsync(tenantContext.Tenant.Id, ct) is { } refusal)
        {
            AddError(refusal.Reason, refusal.Code);
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        var team = new DataTeam { Id = Guid.NewGuid(), TenantId = tenantContext.Tenant.Id, Name = req.Name.Trim() };
        try
        {
            await teams.AddAsync(team, ct);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            AddError(r => r.Name, "There is a team with that name already.", "team-exists");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await audit.WriteAsync(team.TenantId, tenantContext.Member.Id, "team.created", $"Added the team {team.Name}.", "team", team.Id, ct);
        await Send.ResponseAsync(TeamResponse.From(team), StatusCodes.Status201Created, ct);
    }
}
