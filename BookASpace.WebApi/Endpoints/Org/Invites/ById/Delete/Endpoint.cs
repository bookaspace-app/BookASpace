using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Invites.ById.Delete;

/// <summary>Stops a link working. Those who joined with it stay.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, InviteRepository invites, AuditLog audit) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/t/{slug}/invites/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;
        var now = DateTimeOffset.UtcNow;
        if (!await invites.ExistsAsync(tenantId, id, ct))
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        // One that is already revoked keeps the time it was
        if (await invites.RevokeAsync(tenantId, id, now, ct))
        {
            await audit.WriteAsync(tenantId, tenantContext.Member.Id, "invite.stopped", "Stopped an invite link.", "invite", id, ct);
        }

        await Send.NoContentAsync(ct);
    }
}
