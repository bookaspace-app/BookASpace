using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Invites.Get;

/// <summary>The invite links the organization has made, the latest 100, and whether each still works. The links themselves aren't kept, only shown when made.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, InviteRepository invites) : EndpointWithoutRequest<List<InviteResponse>>
{
    public override void Configure()
    {
        Get("/t/{slug}/invites");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var list = await invites.ListLatestAsync(tenantId, 100, ct);
        var now = DateTimeOffset.UtcNow;
        await Send.OkAsync(list.Select(i => InviteResponse.From(i, now)).ToList(), ct);
    }
}
