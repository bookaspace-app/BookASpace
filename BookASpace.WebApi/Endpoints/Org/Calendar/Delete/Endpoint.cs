using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.CalendarSync;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Calendar.Delete;

/// <summary>Stops copying bookings to the calendar. Events already there are left.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, CalendarConnector calendars) : EndpointWithoutRequest
{
    public override void Configure()
    {
        Delete("/t/{slug}/calendar");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        await calendars.DisconnectAsync(tenantContext.Tenant.Id, tenantContext.Member.Id, ct);
        await Send.NoContentAsync(ct);
    }
}