using BookASpace.WebApi.Bookings;
using FastEndpoints;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Put;

public class Validator : Validator<Request>
{
    public Validator()
    {
        this.BookingTitle();
        this.BookingTexts();
        RuleFor(r => r.EndDateTime).NotNull().When(r => r.StartDateTime is not null).WithMessage("The end is needed when changing the time.");
        RuleFor(r => r.StartDateTime).NotNull().When(r => r.EndDateTime is not null).WithMessage("The start is needed when changing the time.");
    }
}
