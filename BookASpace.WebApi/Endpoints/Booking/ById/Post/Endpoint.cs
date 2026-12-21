using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Events;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Post;

public class Endpoint(
    IBookingService bookingService,
    IUserRepository userRepository,
    BackgroundPublisher publisher
) : Endpoint<Request, Entities.Booking>
{
    public override void Configure()
    {
        Post("/Booking/{Id:guid}");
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

        var bookingCreatedBy = await userRepository.FindAsync(
            u => u.Phone == booking.UserPhone,
            ct
        );
        var currentUser = await userRepository.GetAsync(u => u.Phone == phone, ct);

        if (!currentUser.CanManageBookingsOf(bookingCreatedBy))
        {
            AddError("You can only update bookings made by your team.");
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        var previousStartDateTime = booking.StartDateTime;
        var previousEndDateTime = booking.EndDateTime;
        var startDateTime = req.StartDateTime ?? booking.StartDateTime;
        var endDateTime = req.EndDateTime ?? booking.EndDateTime;
        var timeChanged =
            startDateTime != previousStartDateTime || endDateTime != previousEndDateTime;

        if (timeChanged)
        {
            ValidateTimeChange(
                previousStartDateTime,
                previousEndDateTime,
                startDateTime!.Value,
                endDateTime!.Value
            );
            ThrowIfAnyErrors();
        }

        var updated = new Entities.Booking
        {
            Id = booking.Id,
            FacilityName = booking.FacilityName,
            StartDateTime = startDateTime,
            EndDateTime = endDateTime,
            Title = req.Title,
            Description = req.Description,
            ContactName = req.ContactName,
            ContactPhone = req.ContactPhone,
            UserPhone = phone,
        };

        if (!bookingService.CanStore(updated))
        {
            AddError(r => r.Description, "Event information is too long.");
            ThrowIfAnyErrors();
        }

        var result = await bookingService.UpdateAsync(updated, phone!, checkForClash: timeChanged, ct);
        if (result.Updated is not { } saved)
        {
            AddError(r => r.EndDateTime, $"Overlaps with booking {result.ClashesWith}");
            await Send.ErrorsAsync(cancellation: ct);
            return;
        }

        booking = saved;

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
                PreviousStartDateTime = timeChanged ? previousStartDateTime : null,
                PreviousEndDateTime = timeChanged ? previousEndDateTime : null,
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

    /// <summary>
    /// Bookings that are over can't be moved. A booking that hasn't started can move anywhere in
    /// the future; one that is underway keeps its start and can only have its end changed.
    /// </summary>
    private void ValidateTimeChange(
        DateTimeOffset? previousStartDateTime,
        DateTimeOffset? previousEndDateTime,
        DateTimeOffset startDateTime,
        DateTimeOffset endDateTime
    )
    {
        var now = DateTimeOffset.Now;

        if (previousEndDateTime <= now)
        {
            AddError(
                r => r.StartDateTime,
                "This booking is over, so its time can no longer be changed"
            );
            return;
        }

        if (startDateTime != previousStartDateTime && startDateTime < now)
        {
            AddError(
                r => r.StartDateTime,
                previousStartDateTime <= now
                    ? "This booking has started, so only its end time can be changed"
                    : "Start Date Time must be in the future"
            );
        }

        if (endDateTime <= now)
        {
            AddError(r => r.EndDateTime, "End time must be in the future");
        }
    }
}
