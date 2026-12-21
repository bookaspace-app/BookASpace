using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.Post;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql, TenantQuotas quotas, AuditLog audit) : Endpoint<Request, FacilityResponse>
{
    public override void Configure()
    {
        Post("/t/{slug}/Facilities");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        if (await quotas.CheckFacilityAsync(tenantId, ct) is { } refusal)
        {
            AddError(refusal.Reason, refusal.Code);
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        var teamIds = req.TeamIds.Distinct().ToList();
        if (!await FacilityResponse.AllTeamsAreInAsync(sql, tenantId, teamIds, ct))
        {
            AddError(r => r.TeamIds, "One of the teams isn't one of this organization's.", "team-unknown");
            await Send.ErrorsAsync(StatusCodes.Status400BadRequest, ct);
            return;
        }

        var facility = new DataFacility
        {
            Id = Guid.NewGuid(),
            TenantId = tenantId,
            Name = req.Name.Trim(),
            Category = string.IsNullOrWhiteSpace(req.Category) ? null : req.Category.Trim(),
            AvailableToAll = req.AvailableToAll,
        };

        try
        {
            using var tran = sql.Ado.UseTran();
            await sql.Insertable(facility).ExecuteCommandAsync(ct);
            if (teamIds.Count > 0)
            {
                await sql.Insertable(teamIds.Select(teamId => new FacilityTeamAccess { Id = Guid.NewGuid(), TenantId = tenantId, FacilityId = facility.Id, TeamId = teamId }).ToList()).ExecuteCommandAsync(ct);
            }

            await audit.WriteAsync(tenantId, tenantContext.Member.Id, "facility.created", $"Added the facility {facility.Name}.", "facility", facility.Id, ct);
            tran.CommitTran();
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            AddError(r => r.Name, "There is a facility with that name already.", "facility-exists");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await Send.ResponseAsync(FacilityResponse.From(facility, teamIds), StatusCodes.Status201Created, ct);
    }
}
