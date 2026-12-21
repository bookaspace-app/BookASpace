using BookASpace.WebApi.Bookings;
using FastEndpoints;

namespace BookASpace.WebApi.Endpoints.Booking.Post;

public class Validator : Validator<Request>
{
    public Validator()
    {
        RuleFor(r => r.StartDateTime).StartsInTheFuture();
        RuleFor(r => r.EndDateTime).EndsAfterStart(r => r.StartDateTime);
        RuleFor(r => r.StartDateTime).OnHalfHour();
        RuleFor(r => r.EndDateTime).OnHalfHour();
        this.BookingTitle();
    }
}
