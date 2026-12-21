using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Events;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Delete;

public class Endpoint(
    IBookingService bookingService,
    IUserRepository userRepository,
    BackgroundPublisher publisher
) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/booking/{id:guid}");
        Claims("Phone");
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var phone = User.ClaimValue("Phone");

        var booking = await bookingService.FindAsync(req.Id, ct);
        if (booking is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        var bookedBy = await userRepository.FindAsync(u => u.Phone == booking.UserPhone, ct);
        var currentUser = await userRepository.GetAsync(u => u.Phone == phone, ct);

        // Anyone in the same team can cancel each other's bookings. Admins can cancel any booking.
        if (!currentUser.IsAdmin && !currentUser.CanManageBookingsOf(bookedBy))
        {
            AddError("You can only cancel bookings made by your team.");
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        await bookingService.DeleteAsync(booking.Id, phone!, ct);
        publisher.Publish(
            new BookingDeletedEvent
            {
                Id = booking.Id,
                FacilityName = booking.FacilityName,
                Title = booking.Title,
                Description = booking.Description,
                ContactName = booking.ContactName,
                ContactPhone = booking.ContactPhone,
                StartDateTime = booking.StartDateTime,
                EndDateTime = booking.EndDateTime,
                UserPhone = booking.UserPhone,
                CancelledByPhone = phone,
            }
        );

        await Send.NoContentAsync(ct);
    }
}
