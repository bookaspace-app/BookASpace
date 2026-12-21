using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Dtos;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Admin.Bookings.Get;

public class Endpoint(IUserRepository userRepository, IBookingService bookingService)
    : EndpointWithoutRequest<IEnumerable<BookingWithUser>>
{
    public override void Configure()
    {
        Get("/Admin/Bookings");
        AllowAnonymous();
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var phone = User.ClaimValue("Phone");
        if (phone is null)
        {
            throw new Exception("User does not exist");
        }

        var currentUser = await userRepository.FindAsync(u => u.Phone == phone, ct);
        if (currentUser?.IsAdmin != true)
        {
            throw new Exception("You do not have permission to access admin bookings.");
        }

        var all = await bookingService.ListAsync(ct);
        var users = await userRepository.GetByPhoneAsync(ct);

        var withUser = all.Select(booking => new BookingWithUser
        {
            Id = booking.Id,
            FacilityName = booking.FacilityName,
            Title = booking.Title,
            Description = booking.Description,
            ContactName = booking.ContactName,
            ContactPhone = booking.ContactPhone,
            StartDateTime = booking.StartDateTime,
            EndDateTime = booking.EndDateTime,
            User = users.GetValueOrDefault(booking.UserPhone ?? string.Empty),
        });

        await Send.OkAsync(withUser.OrderByDescending(b => b.StartDateTime), ct);
    }
}
