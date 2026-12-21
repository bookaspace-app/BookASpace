using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.RateLimiting;
using Microsoft.AspNetCore.RateLimiting;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Invites.ByToken.Get;

/// <summary>
/// What a link is for, so somebody can see where they are joining before they do. A link that doesn't work, for
/// whatever reason, is not found, so they can't be told apart.
/// </summary>
[RequiresClerk]
public class Endpoint(ICurrentAccount currentAccount, InviteRepository invites, TenantRepository tenants) : Endpoint<Request, Response>
{
    public override void Configure()
    {
        Get("/invites/{token}");
        AuthSchemes(ClerkAuthentication.Scheme);
        Options(x => x.RequireRateLimiting(RateLimitPolicies.Join));
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        if (await currentAccount.GetAsync(ct) is null)
        {
            await Send.UnauthorizedAsync(ct);
            return;
        }

        var hash = InviteTokens.Hash(req.Token);
        var now = DateTimeOffset.UtcNow;
        var invite = await invites.FindUsableByTokenHashAsync(hash, now, ct);
        var tenant = invite is null ? null : await tenants.FindActiveAsync(invite.TenantId, ct);
        if (tenant is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        await Send.OkAsync(new Response { OrganizationName = tenant.Name, RequiresApproval = tenant.RequiresApproval }, ct);
    }
}
