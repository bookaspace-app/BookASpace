using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Delete;

/// <summary>Cancels a booking, which is kept. Its own booker, anyone in their team and admins can.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, MemberRepository members, TenantBookings bookings) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/t/{slug}/bookings/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenant = tenantContext.Tenant;
        var member = tenantContext.Member;
        var row = await bookings.FindAsync(tenant.Id, req.Id, ct);
        if (row is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        var bookedById = row.BookedByMemberId;
        var bookedBy = await members.FindAsync(tenant.Id, bookedById, ct);
        if (!BookingRules.CanManage(member, bookedBy))
        {
            AddError("You can only cancel bookings made by you or your team.", "not-yours");
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        if (!await bookings.CancelAsync(tenant.Id, member, row.Id, ct))
        {
            // Somebody else cancelled it in the meantime
            await Send.NotFoundAsync(ct);
            return;
        }

        await Send.NoContentAsync(ct);
    }
}
