using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.ById.Delete;

/// <summary>Takes a facility away, unless anything was ever booked on it, as its bookings would have nothing to be for.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, FacilityRepository facilities, Database database, AuditLog audit) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/t/{slug}/facilities/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;

        using var tran = database.BeginTransaction();
        // Locked the way bookings lock it, so that one made at the moment it is deleted is either seen here or finds it gone
        var facility = await facilities.FindLockedAsync(tenantId, id, ct);
        if (facility is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        if (await facilities.HasBookingsLockedAsync(tenantId, id, ct))
        {
            AddError("Something has been booked on it, so it can't be deleted.", "facility-in-use");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await facilities.DeleteAsync(tenantId, id, ct);
        await audit.WriteAsync(tenantId, tenantContext.Member.Id, "facility.deleted", $"Deleted the facility {facility.Name}.", "facility", id, ct);
        tran.Commit();

        await Send.NoContentAsync(ct);
    }
}
