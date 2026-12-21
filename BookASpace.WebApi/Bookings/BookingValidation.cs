using BookASpace.WebApi.Dtos;
using FluentValidation;

namespace BookASpace.WebApi.Bookings;

/// <summary>The rules of what a booking request says, for the validators of every endpoint that makes or changes one.</summary>
public static class BookingValidation
{
    public static void BookingTitle<T>(this AbstractValidator<T> validator)
        where T : BookingBody =>
        validator.RuleFor(r => r.Title).NotEmpty().MaximumLength(BookingRules.MaxTitleLength);

    public static void BookingTexts<T>(this AbstractValidator<T> validator)
        where T : BookingBody
    {
        validator.RuleFor(r => r.Description).MaximumLength(BookingRules.MaxDescriptionLength);
        validator.RuleFor(r => r.ContactName).MaximumLength(BookingRules.MaxContactNameLength);
        validator.RuleFor(r => r.ContactPhone).MaximumLength(BookingRules.MaxContactPhoneLength);
    }

    /// <summary>At least one, and no more than <see cref="BookingRules.MaxSlots"/>. The messages are the endpoint's own.</summary>
    public static IRuleBuilderOptions<T, List<TSlot>> BookingSlots<T, TSlot>(this IRuleBuilder<T, List<TSlot>> rule, string noneMessage, string tooManyMessage) =>
        rule.NotEmpty().WithMessage(noneMessage).Must(slots => slots.Count <= BookingRules.MaxSlots).WithMessage(tooManyMessage);
}
