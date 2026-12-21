using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Events;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Admin.Bookings.Put;

public class Request
{
    [RouteParam]
    public Guid Id { get; set; }
    public string? Title { get; set; }
    public string? Description { get; set; }
    public string? ContactName { get; set; }
    public string? ContactPhone { get; set; }
}

public class Endpoint(
    IBookingService bookingService,
    IUserRepository userRepository,
    BackgroundPublisher publisher
) : Endpoint<Request, Entities.Booking>
{
    public override void Configure()
    {
        Put("/admin/bookings/{id:guid}");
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
            throw new Exception("You do not have permission to edit bookings.");
        }

        var booking = await bookingService.FindAsync(req.Id, ct);
        if (booking is null)
        {
            throw new Exception("Booking does not exist.");
        }

        booking.Title = req.Title;
        booking.Description = req.Description;
        booking.ContactName = req.ContactName;
        booking.ContactPhone = req.ContactPhone;

        await bookingService.UpdateAsync(booking, phone, checkForClash: false, ct);

        publisher.Publish(
            new BookingUpdatedEvent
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
            }
        );

        await Send.OkAsync(booking, ct);
    }
}
