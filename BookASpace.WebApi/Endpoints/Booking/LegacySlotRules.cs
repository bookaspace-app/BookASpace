using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Booking;

/// <summary>
/// The rules for the times of a booking made by someone signed in with their phone number, which are worded and
/// numbered in their own way, and are for half hours whatever the organization's slot is. The tenant endpoints
/// check the same things against the organization's slot, and refuse with codes, see <c>Bookings/BookingRules</c>.
/// </summary>
internal static class LegacySlotRules
{
    private const string NotInFuture = "Start Date Time must be in the future";
    private const string NotAfterStart = "End time must be after start time";
    private const string NotHalfHour = "Duration must be in 30 minute intervals";

    public static IRuleBuilderOptions<T, DateTimeOffset> StartsInTheFuture<T>(this IRuleBuilder<T, DateTimeOffset> rule) =>
        rule.Must(start => start >= DateTimeOffset.Now).WithMessage(NotInFuture);

    public static IRuleBuilderOptions<T, DateTimeOffset> EndsAfterStart<T>(this IRuleBuilder<T, DateTimeOffset> rule, Func<T, DateTimeOffset> start) =>
        rule.Must((x, end) => end > start(x)).WithMessage(NotAfterStart);

    public static IRuleBuilderOptions<T, DateTimeOffset?> EndsAfterStart<T>(this IRuleBuilder<T, DateTimeOffset?> rule, Func<T, DateTimeOffset?> start) =>
        rule.Must((x, end) => end > start(x)).WithMessage(NotAfterStart);

    public static IRuleBuilderOptions<T, DateTimeOffset> OnHalfHour<T>(this IRuleBuilder<T, DateTimeOffset> rule) =>
        rule.Must(time => time.Minute % 30 == 0).WithMessage(NotHalfHour);

    public static IRuleBuilderOptions<T, DateTimeOffset?> OnHalfHour<T>(this IRuleBuilder<T, DateTimeOffset?> rule) =>
        rule.Must(time => time!.Value.Minute % 30 == 0).WithMessage(NotHalfHour);
}
