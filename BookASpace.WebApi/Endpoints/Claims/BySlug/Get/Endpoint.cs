using FastEndpoints;
using BookASpace.WebApi.RateLimiting;
using Microsoft.AspNetCore.RateLimiting;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Claims;

namespace BookASpace.WebApi.Endpoints.Claims.BySlug.Get;

/// <summary>
/// Whether the signed-in user can claim an imported member in this organization (see <see cref="MemberClaims"/>). Any reason
/// they can't (no such organization, claiming turned off, already a member) is the same 404.
/// </summary>
[RequiresClerk]
public class Endpoint(ICurrentAccount currentAccount, MemberClaims claims) : Endpoint<Request, Response>
{
    public override void Configure()
    {
        Get("/claims/{slug}");
        AuthSchemes(ClerkAuthentication.Scheme);
        Options(x => x.RequireRateLimiting(RateLimitPolicies.Join));
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var account = await currentAccount.GetAsync(ct);
        if (account is null)
        {
            await Send.UnauthorizedAsync(ct);
            return;
        }

        var tenant = await claims.ClaimableAsync(req.Slug, account.Id, ct);
        if (tenant is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        await Send.OkAsync(new Response { OrganizationName = tenant.Name }, ct);
    }
}
