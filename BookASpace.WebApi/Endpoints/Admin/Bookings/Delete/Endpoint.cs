using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Events;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Admin.Bookings.Delete;

public class Request
{
    [RouteParam]
    public Guid Id { get; set; }
}

public class Endpoint(
    IBookingService bookingService,
    IUserRepository userRepository,
    BackgroundPublisher publisher
) : Endpoint<Request>
{
    public override void Configure()
    {
        Delete("/admin/bookings/{id:guid}");
        AllowAnonymous();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var phone = User.ClaimValue("Phone");
        if (phone is null)
        {
            throw new Exception("User does not exist");
        }

        var currentUser = await userRepository.FindAsync(u => u.Phone == phone, ct);
        if (currentUser?.IsAdmin != true)
        {
            throw new Exception("You do not have permission to delete bookings.");
        }

        var booking = await bookingService.FindAsync(req.Id, ct);
        if (booking is null)
        {
            throw new Exception("Booking does not exist.");
        }

        await bookingService.DeleteAsync(booking.Id, phone, ct);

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
