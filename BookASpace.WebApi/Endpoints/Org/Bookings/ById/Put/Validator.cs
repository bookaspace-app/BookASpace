using BookASpace.WebApi.Bookings;
using FastEndpoints;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Put;

public class Validator : Validator<Request>
{
    public Validator()
    {
        RuleFor(r => r.Title).NotEmpty().MaximumLength(BookingRules.MaxTitleLength);
        RuleFor(r => r.Description).MaximumLength(2000);
        RuleFor(r => r.ContactName).MaximumLength(200);
        RuleFor(r => r.ContactPhone).MaximumLength(32);
        RuleFor(r => r.EndDateTime).NotNull().When(r => r.StartDateTime is not null).WithMessage("The end is needed when changing the time.");
        RuleFor(r => r.StartDateTime).NotNull().When(r => r.EndDateTime is not null).WithMessage("The start is needed when changing the time.");
    }
}
