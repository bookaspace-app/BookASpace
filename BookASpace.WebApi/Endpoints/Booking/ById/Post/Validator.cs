using BookASpace.WebApi.Bookings;
using FastEndpoints;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Post;

public class Validator : Validator<Request>
{
    public Validator()
    {
        this.BookingTitle();

        RuleFor(r => r.EndDateTime)
            .NotNull()
            .When(r => r.StartDateTime is not null)
            .WithMessage("End time is required when changing the time slot");

        RuleFor(r => r.StartDateTime)
            .NotNull()
            .When(r => r.EndDateTime is not null)
            .WithMessage("Start time is required when changing the time slot");

        When(
            r => r.StartDateTime is not null && r.EndDateTime is not null,
            () =>
            {
                RuleFor(r => r.EndDateTime).EndsAfterStart(r => r.StartDateTime);
                RuleFor(r => r.StartDateTime).OnHalfHour();
                RuleFor(r => r.EndDateTime).OnHalfHour();
            }
        );
    }
}
