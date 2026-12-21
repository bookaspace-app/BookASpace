using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.Bookable.Get;

/// <summary>The facilities the caller can book, which is what they are asked to pick from.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, FacilityRepository facilities) : EndpointWithoutRequest<List<Response>>
{
    public override void Configure()
    {
        Get("/t/{slug}/facilities/bookable");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var member = tenantContext.Member;
        var list = await facilities.ListByCategoryAsync(tenantId, ct);
        var access = await facilities.TeamAccessAsync(tenantId, ct);

        await Send.OkAsync(
            list
                .Where(f => BookingRules.CanBook(member, f, access[f.Id].ToHashSet()))
                .Select(f => new Response { Id = f.Id, Name = f.Name, Category = f.Category })
                .ToList(),
            ct
        );
    }
}
