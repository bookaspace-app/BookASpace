using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Post;

public class Endpoint(
    IBookingService bookingService,
    IUserRepository userRepository
) : Endpoint<Request, Entities.Booking>
{
    public override void Configure()
    {
        Post("/booking/{id:guid}");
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
                previousStartDateTime!.Value,
                previousEndDateTime!.Value,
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

        await Send.CreatedAtAsync<Booking.ById.Get.Endpoint>(
            new { booking.Id },
            booking,
            verb: Http.GET,
            cancellation: ct
        );
    }

    /// <summary>The rule is <see cref="BookingRules.CheckTimeChange"/>. Here is how this endpoint words it.</summary>
    private void ValidateTimeChange(
        DateTimeOffset previousStartDateTime,
        DateTimeOffset previousEndDateTime,
        DateTimeOffset startDateTime,
        DateTimeOffset endDateTime
    )
    {
        var problems = BookingRules.CheckTimeChange(previousStartDateTime, previousEndDateTime, startDateTime, endDateTime, DateTimeOffset.Now);
        if (problems.HasFlag(TimeChangeProblems.Over))
        {
            AddError(r => r.StartDateTime, "This booking is over, so its time can no longer be changed");
            return;
        }

        // Unlike the organizations' endpoints, this one lets the start of a booking that is underway move to a later time
        if (problems.HasFlag(TimeChangeProblems.Started) && startDateTime < DateTimeOffset.Now)
        {
            AddError(r => r.StartDateTime, "This booking has started, so only its end time can be changed");
        }
        else if (problems.HasFlag(TimeChangeProblems.StartPast))
        {
            AddError(r => r.StartDateTime, "Start Date Time must be in the future");
        }

        if (problems.HasFlag(TimeChangeProblems.EndPast))
        {
            AddError(r => r.EndDateTime, "End time must be in the future");
        }
    }
}
