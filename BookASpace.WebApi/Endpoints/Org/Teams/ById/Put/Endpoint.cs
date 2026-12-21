using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataTeam = BookASpace.WebApi.Data.Entities.Team;

namespace BookASpace.WebApi.Endpoints.Org.Teams.ById.Put;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql, AuditLog audit) : Endpoint<Request, TeamResponse>
{
    public override void Configure()
    {
        Put("/t/{slug}/Teams/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;
        var name = req.Name.Trim();
        var team = await sql.Queryable<DataTeam>().FirstAsync(u => u.Id == id && u.TenantId == tenantId, ct);
        if (team is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        try
        {
            await sql.Updateable<DataTeam>().SetColumns(u => new DataTeam { Name = name }).Where(u => u.Id == id && u.TenantId == tenantId).ExecuteCommandAsync(ct);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            AddError(r => r.Name, "There is a team with that name already.", "team-exists");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        if (team.Name != name)
        {
            await audit.WriteAsync(tenantId, tenantContext.Member.Id, "team.renamed", $"Renamed the team {team.Name} to {name}.", "team", id, ct);
        }

        team.Name = name;
        await Send.OkAsync(TeamResponse.From(team), ct);
    }
}
