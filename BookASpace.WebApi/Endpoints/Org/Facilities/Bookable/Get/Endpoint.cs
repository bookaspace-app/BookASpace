using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Endpoints.Org.Facilities.Bookable.Get;

/// <summary>The facilities the caller can book, which is what they are asked to pick from.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql) : EndpointWithoutRequest<List<Response>>
{
    public override void Configure()
    {
        Get("/t/{slug}/Facilities/Bookable");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var member = tenantContext.Member;
        var facilities = await sql.Queryable<DataFacility>().Where(f => f.TenantId == tenantId).OrderBy(f => f.Category).OrderBy(f => f.Name).ToListAsync(ct);
        var access = (await sql.Queryable<FacilityTeamAccess>().Where(a => a.TenantId == tenantId).ToListAsync(ct)).ToLookup(a => a.FacilityId, a => a.TeamId);

        await Send.OkAsync(
            facilities
                .Where(f => BookingRules.CanBook(member, f, access[f.Id].ToHashSet()))
                .Select(f => new Response { Id = f.Id, Name = f.Name, Category = f.Category })
                .ToList(),
            ct
        );
    }
}
