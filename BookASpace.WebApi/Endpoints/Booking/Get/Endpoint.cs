using FastEndpoints;
using BookASpace.WebApi.Dtos;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Booking.Get;

public class Endpoint(IUserRepository userRepository, IBookingService bookingService)
    : EndpointWithoutRequest<IEnumerable<BookingWithUser>>
{
    public override void Configure()
    {
        Get("/Booking");
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var all = await bookingService.ListAsync(ct);

        var userPhone = Query<string?>("userPhone", false);
        if (userPhone is not null)
        {
            all = all.Where(b => b.UserPhone == userPhone).ToList();
        }

        var startsAfter = Query<DateTime?>("startsAfter", false);
        if (startsAfter is not null)
        {
            all = all.Where(b => b.StartDateTime >= startsAfter).ToList();
        }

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
