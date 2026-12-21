using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Events;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Booking.Post;

public class Endpoint(
    IBookingService bookingService,
    IUserRepository userRepository,
    IFacilityRepository facilityRepository,
    BackgroundPublisher publisher
) : Endpoint<Request, Entities.Booking>
{
    public override void Configure()
    {
        Post("/booking");
        Claims("Phone");
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var phone = User.ClaimValue("Phone");

        var facility = await facilityRepository.FindAsync(f => f.Name == req.FacilityName, ct);
        if (facility?.Scope is null)
        {
            await Send.NotFoundAsync(cancellation: ct);
            return;
        }

        var user = await userRepository.GetAsync(u => u.Phone == phone, ct);
        if (user.TeamName is null)
        {
            throw new Exception("User must have team specified in order to book facilities.");
        }

        if (!facility.AvailableForAll && !facility.Scope.Contains(user.TeamName))
        {
            AddError(r => r.FacilityName, $"You do not have permission to book this facility");
            await Send.ErrorsAsync(cancellation: ct);
            return;
        }

        var booking = new Entities.Booking
        {
            StartDateTime = req.StartDateTime,
            EndDateTime = req.EndDateTime,
            Title = req.Title,
            Description = req.Description,
            FacilityName = req.FacilityName,
            ContactName = req.ContactName,
            ContactPhone = req.ContactPhone,
            UserPhone = phone,
        };

        var result = await bookingService.CreateAsync([booking], ct);
        if (!result.Succeeded)
        {
            AddError(r => r.EndDateTime, $"Overlaps with booking {result.Conflicts[0].WithBookingId}");
            await Send.ErrorsAsync(cancellation: ct);
            return;
        }

        publisher.Publish(
            new BookingCreatedEvent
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

        await Send.CreatedAtAsync<Booking.ById.Get.Endpoint>(
            new { booking.Id },
            booking,
            verb: Http.GET,
            cancellation: ct
        );
    }
}
