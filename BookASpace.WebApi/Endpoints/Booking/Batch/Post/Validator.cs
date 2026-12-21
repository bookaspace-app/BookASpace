using BookASpace.WebApi.Bookings;
using FastEndpoints;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Booking.Batch.Post;

public class Validator : Validator<Request>
{
    public Validator()
    {
        this.BookingTitle();
        RuleFor(r => r.Slots).BookingSlots("Select at least one time slot", $"A batch can have at most {BookingRules.MaxSlots} bookings");

        RuleForEach(r => r.Slots)
            .ChildRules(slot =>
            {
                slot.RuleFor(s => s.FacilityName).NotEmpty();
                slot.RuleFor(s => s.StartDateTime).StartsInTheFuture();
                slot.RuleFor(s => s.EndDateTime).EndsAfterStart(s => s.StartDateTime);
                slot.RuleFor(s => s.StartDateTime).OnHalfHour();
                slot.RuleFor(s => s.EndDateTime).OnHalfHour();
            });
    }
}
