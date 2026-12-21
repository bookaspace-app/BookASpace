using FastEndpoints;
using BookASpace.WebApi.Endpoints.Org.Bookings;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Get;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, BookingViews views, TenantBookings bookings) : Endpoint<Request, BookingResponse>
{
    public override void Configure()
    {
        Get("/t/{slug}/bookings/{id}");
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

        await Send.OkAsync((await views.ToResponsesAsync(tenantContext, [row], ct)).Single(), ct);
    }
}
