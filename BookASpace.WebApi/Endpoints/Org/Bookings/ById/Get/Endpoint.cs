using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Tenancy;
using SqlSugar;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Get;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql, TenantBookings bookings) : Endpoint<Request, BookingResponse>
{
    public override void Configure()
    {
        Get("/t/{slug}/Bookings/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var row = await bookings.FindAsync(tenantContext.Tenant.Id, req.Id, ct);
        if (row is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        await Send.OkAsync((await BookingViews.ToResponsesAsync(sql, tenantContext, [row], ct)).Single(), ct);
    }
}
