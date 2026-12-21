using BookASpace.WebApi.Bookings;
using FastEndpoints;
using BookASpace.WebApi.Endpoints.Org.Bookings;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.Post;

public class Validator : Validator<Request>
{
    public const int MaxSlots = 50;

    public Validator()
    {
        RuleFor(r => r.Title).NotEmpty().MaximumLength(BookingRules.MaxTitleLength);
        RuleFor(r => r.Description).MaximumLength(2000);
        RuleFor(r => r.ContactName).MaximumLength(200);
        RuleFor(r => r.ContactPhone).MaximumLength(32);
        RuleFor(r => r.Slots).NotEmpty().WithMessage("Select at least one time slot").Must(s => s.Count <= MaxSlots).WithMessage($"At most {MaxSlots} can be booked together");
    }
}
