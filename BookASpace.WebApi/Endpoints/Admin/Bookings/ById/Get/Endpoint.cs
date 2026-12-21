using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Dtos;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Admin.Bookings.ById.Get;

public class Request
{
    [RouteParam]
    public Guid Id { get; set; }
}

public class Endpoint(IBookingService bookingService, IUserRepository userRepository)
    : Endpoint<Request, BookingWithUser>
{
    public override void Configure()
    {
        Get("/Admin/Bookings/{Id:guid}");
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
            throw new Exception("You do not have permission to access this booking.");
        }

        var booking = await bookingService.FindAsync(req.Id, ct);
        if (booking is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        var bookedBy = await userRepository.FindAsync(u => u.Phone == booking.UserPhone, ct);

        await Send.OkAsync(
            new BookingWithUser
            {
                Id = booking.Id,
                FacilityName = booking.FacilityName,
                Title = booking.Title,
                Description = booking.Description,
                ContactName = booking.ContactName,
                ContactPhone = booking.ContactPhone,
                StartDateTime = booking.StartDateTime,
                EndDateTime = booking.EndDateTime,
                User = bookedBy,
            },
            ct
        );
    }
}
