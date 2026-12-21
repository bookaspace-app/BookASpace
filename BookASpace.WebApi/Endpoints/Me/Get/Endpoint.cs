using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;

namespace BookASpace.WebApi.Endpoints.Me.Get;

/// <summary>Who is signed in, and which organizations they are in: what the app needs to decide where to take them.</summary>
[RequiresClerk]
public class Endpoint(ICurrentAccount currentAccount, MemberRepository members, TenantRepository tenantRepository) : EndpointWithoutRequest<Response>
{
    public override void Configure()
    {
        Get("/me");
        AuthSchemes(ClerkAuthentication.Scheme);
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var account = await currentAccount.GetAsync(ct);
        if (account is null)
        {
            await Send.UnauthorizedAsync(ct);
            return;
        }

        var accountId = account.Id;
        var places = await members.ListOfAccountAsync(accountId, includeRemoved: false, ct);
        var tenants = await tenantRepository.ListAsync(places.Select(m => m.TenantId).Distinct().ToList(), ct);

        await Send.OkAsync(
            new Response
            {
                Id = account.Id,
                Name = account.Name,
                Email = account.Email,
                Memberships = places
                    .Where(m => tenants.ContainsKey(m.TenantId))
                    .Select(m => new Membership
                    {
                        TenantSlug = tenants[m.TenantId].Slug,
                        TenantName = tenants[m.TenantId].Name,
                        Role = m.Role,
                        Status = m.Status,
                        DisplayName = m.DisplayName,
                        TenantStatus = tenants[m.TenantId].Status,
                        DeleteAfter = tenants[m.TenantId].Status == TenantStatus.PendingDeletion ? tenants[m.TenantId].DeleteAfter : null,
                    })
                    .OrderBy(m => m.TenantName)
                    .ToList(),
            },
            ct
        );
    }
}
