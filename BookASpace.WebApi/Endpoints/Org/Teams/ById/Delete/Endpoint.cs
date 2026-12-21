using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataBooking = BookASpace.WebApi.Data.Entities.Booking;
using DataTeam = BookASpace.WebApi.Data.Entities.Team;

namespace BookASpace.WebApi.Endpoints.Org.Teams.ById.Delete;

/// <summary>
/// Takes a team away, unless people are in it or bookings were made for it, as those would lose theirs. Members who
/// have left don't count: they lose it, and the facilities it could book are no longer available to it.
/// </summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql, AuditLog audit) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/t/{slug}/Teams/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;
        var removed = MemberStatus.Removed;

        using var tran = sql.Ado.UseTran();
        var team = await sql.Queryable<DataTeam>().Where(u => u.Id == id && u.TenantId == tenantId).TranLock(DbLockType.Wait).FirstAsync(ct);
        if (team is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        var members = await sql.Queryable<TenantMember>().Where(m => m.TenantId == tenantId && m.TeamId == id && m.Status != removed).CountAsync(ct);
        var bookings = await sql.Queryable<DataBooking>().Where(b => b.TenantId == tenantId && b.TeamId == id).CountAsync(ct);
        if (members > 0 || bookings > 0)
        {
            AddError("Move the people in it to another team first, and a team that bookings were made for can't be deleted.", "team-in-use");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await sql.Updateable<TenantMember>().SetColumns(m => new TenantMember { TeamId = null }).Where(m => m.TenantId == tenantId && m.TeamId == id).ExecuteCommandAsync(ct);
        await sql.Deleteable<FacilityTeamAccess>().Where(a => a.TenantId == tenantId && a.TeamId == id).ExecuteCommandAsync(ct);
        await sql.Deleteable<DataTeam>().Where(u => u.Id == id && u.TenantId == tenantId).ExecuteCommandAsync(ct);
        await audit.WriteAsync(tenantId, tenantContext.Member.Id, "team.deleted", $"Deleted the team {team.Name}.", "team", id, ct);
        tran.CommitTran();

        await Send.NoContentAsync(ct);
    }
}
