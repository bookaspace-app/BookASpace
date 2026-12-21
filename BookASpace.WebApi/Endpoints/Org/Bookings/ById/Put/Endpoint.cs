using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Endpoints.Org.Bookings;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Put;

/// <summary>
/// Changes what a booking says, and when it is. Whoever made it never changes, and it stays at the facility it was made
/// for. Its own booker, anyone in their team and admins can change it.
/// </summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, MemberRepository members, BookingViews views, TenantBookings bookings) : Endpoint<Request, BookingResponse>
{
    public override void Configure()
    {
        Put("/t/{slug}/bookings/{id}");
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
            AddError("You can only change bookings made by you or your team.", "not-yours");
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        var start = req.StartDateTime?.ToUniversalTime();
        var end = req.EndDateTime?.ToUniversalTime();
        if ((start ?? row.StartsAt) != row.StartsAt || (end ?? row.EndsAt) != row.EndsAt)
        {
            ValidateTimeChange(row.StartsAt, row.EndsAt, start!.Value, end!.Value, TenantTimeZone.Of(tenant), tenant.SlotMinutes);
            ThrowIfAnyErrors();
        }

        var details = new BookingDetails(req.Title!.Trim(), Clean(req.Description), Clean(req.ContactName), Clean(req.ContactPhone));
        var result = await bookings.UpdateAsync(tenant.Id, member, row.Id, details, start, end, ct);
        if (result.NotFound)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        if (result.Updated is not { } saved)
        {
            AddError(r => r.EndDateTime!, $"Overlaps with booking {result.ClashesWith}.", "clash");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await Send.OkAsync((await views.ToResponsesAsync(tenantContext, [saved], ct)).Single(), ct);
    }

    private static string? Clean(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();

    /// <summary>
    /// Bookings that are over can't be moved. One that hasn't started can move anywhere in the future; one that is
    /// underway keeps its start and can only have its end changed.
    /// </summary>
    private void ValidateTimeChange(DateTimeOffset previousStart, DateTimeOffset previousEnd, DateTimeOffset start, DateTimeOffset end, TimeZoneInfo zone, int slotMinutes)
    {
        var now = DateTimeOffset.UtcNow;
        if (previousEnd <= now)
        {
            AddError(r => r.StartDateTime!, "This booking is over, so its time can no longer be changed.", "over");
            return;
        }

        if (end <= start)
        {
            AddError(r => r.EndDateTime!, "The end has to be after the start.", "end-before-start");
        }

        if (start != previousStart)
        {
            if (previousStart <= now)
            {
                AddError(r => r.StartDateTime!, "This booking has started, so only its end can be changed.", "started");
            }
            else if (start < now)
            {
                AddError(r => r.StartDateTime!, "The start has to be in the future.", "start-past");
            }
        }

        if (end <= now)
        {
            AddError(r => r.EndDateTime!, "The end has to be in the future.", "end-past");
        }

        if (!BookingRules.IsOnSlot(start, zone, slotMinutes) || !BookingRules.IsOnSlot(end, zone, slotMinutes))
        {
            AddError(r => r.StartDateTime!, $"Times have to be on the {slotMinutes} minutes.", "not-on-slot");
        }
    }
}
