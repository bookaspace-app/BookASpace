using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.ById.Put;

/// <summary>Replaces what a facility is called, how it is grouped and who can book it.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, FacilityRepository facilities, TeamRepository teams, Database database, AuditLog audit) : Endpoint<Request, FacilityResponse>
{
    public override void Configure()
    {
        Put("/t/{slug}/facilities/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;
        var teamIds = req.TeamIds.Distinct().ToList();
        var name = req.Name.Trim();
        var category = string.IsNullOrWhiteSpace(req.Category) ? null : req.Category.Trim();
        var availableToAll = req.AvailableToAll;

        if (!await teams.AllExistAsync(tenantId, teamIds, ct))
        {
            AddError(r => r.TeamIds, "One of the teams isn't one of this organization's.", "team-unknown");
            await Send.ErrorsAsync(StatusCodes.Status400BadRequest, ct);
            return;
        }

        try
        {
            using var tran = database.BeginTransaction();
            // Locked like it is when somebody books it, so a change and a booking are one after the other
            var facility = await facilities.FindLockedAsync(tenantId, id, ct);
            if (facility is null)
            {
                await Send.NotFoundAsync(ct);
                return;
            }

            await facilities.UpdateAsync(tenantId, id, name, category, availableToAll, teamIds, ct);
            await audit.WriteAsync(
                tenantId,
                tenantContext.Member.Id,
                "facility.changed",
                facility.Name == name ? $"Changed the facility {name}." : $"Changed the facility {facility.Name}, which is now {name}.",
                "facility",
                id,
                ct
            );
            tran.Commit();
            facility.Name = name;
            facility.Category = category;
            facility.IsAvailableToAll = availableToAll;
            await Send.OkAsync(FacilityResponse.From(facility, teamIds), ct);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            AddError(r => r.Name, "There is a facility with that name already.", "facility-exists");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
        }
    }
}
