using BookASpace.WebApi.Bookings;
using FastEndpoints;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.Post;

public class Validator : Validator<Request>
{
    public Validator()
    {
        this.BookingTitle();
        this.BookingTexts();
        RuleFor(r => r.Slots).BookingSlots("Select at least one time slot", $"At most {BookingRules.MaxSlots} can be booked together");
    }
}
