using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Members.Get;

/// <summary>Everyone in the organization, for its admins to manage, including those waiting to be let in.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, MemberRepository members) : Endpoint<Request, List<MemberResponse>>
{
    public override void Configure()
    {
        Get("/t/{slug}/members");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var list = await members.ListAsync(tenantId, req.IncludeRemoved, ct);

        await Send.OkAsync(list.Select(MemberResponse.From).ToList(), ct);
    }
}
