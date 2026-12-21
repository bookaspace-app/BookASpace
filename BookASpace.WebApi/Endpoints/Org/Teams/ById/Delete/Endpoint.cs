using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Teams.ById.Delete;

/// <summary>
/// Takes a team away, unless people are in it or bookings were made for it, as those would lose theirs. Members who
/// have left don't count: they lose it, and the facilities it could book are no longer available to it.
/// </summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, TeamRepository teams, Database database, AuditLog audit) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/t/{slug}/teams/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;

        using var tran = database.BeginTransaction();
        var team = await teams.FindLockedAsync(tenantId, id, ct);
        if (team is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        if (await teams.IsInUseAsync(tenantId, id, ct))
        {
            AddError("Move the people in it to another team first, and a team that bookings were made for can't be deleted.", "team-in-use");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        // The database takes the team away from its members and facilities
        await teams.DeleteAsync(tenantId, id, ct);
        await audit.WriteAsync(tenantId, tenantContext.Member.Id, "team.deleted", $"Deleted the team {team.Name}.", "team", id, ct);
        tran.Commit();

        await Send.NoContentAsync(ct);
    }
}
