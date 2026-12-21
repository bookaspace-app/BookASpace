using BookASpace.WebApi.Data.Entities;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Bookings;

/// <summary>Who can do what with bookings of an organization, and when they can start and end.</summary>
public static class BookingRules
{
    // The most each text of a booking holds, which is the length of its column
    public const int MaxTitleLength = 100;
    public const int MaxDescriptionLength = 2000;
    public const int MaxContactNameLength = 200;
    public const int MaxContactPhoneLength = 32;

    /// <summary>The most bookings one request can make together.</summary>
    public const int MaxSlots = 50;

    /// <summary>Admins can book anything. Others can book what is available to all, and what their team has been given.</summary>
    public static bool CanBook(TenantMember member, DataFacility facility, IReadOnlySet<Guid> teamsWithAccess) =>
        member.Role == MemberRole.Admin
        || facility.IsAvailableToAll
        || (member.TeamId is { } team && teamsWithAccess.Contains(team));

    /// <summary>
    /// Whether the member can change or cancel a booking: their own, those of somebody in their team, and any if they
    /// are an admin.
    /// </summary>
    public static bool CanManage(TenantMember member, TenantMember? bookedBy) =>
        member.Role == MemberRole.Admin
        || bookedBy?.Id == member.Id
        || (member.TeamId is { } team && bookedBy?.TeamId == team);

    /// <summary>
    /// Whether the time is on a slot, which is worked out in the organization's time zone, not in whichever offset
    /// it was sent in.
    /// </summary>
    public static bool IsOnSlot(DateTimeOffset time, TimeZoneInfo zone, int slotMinutes) =>
        TimeZoneInfo.ConvertTime(time, zone).TimeOfDay.Ticks % TimeSpan.FromMinutes(slotMinutes).Ticks == 0;

    /// <summary>
    /// What stops a booking from being moved to a new time. A booking that is over can't be moved. One that hasn't started
    /// can move anywhere in the future; one that is underway keeps its start and can only have its end changed.
    /// </summary>
    /// <remarks>
    /// The rule is here once. The two kinds of endpoint, see <c>Endpoints/Booking</c> and <c>Endpoints/Org/Bookings</c>, word
    /// what they refuse differently, and so each adds its own errors for these.
    /// </remarks>
    public static TimeChangeProblems CheckTimeChange(DateTimeOffset previousStart, DateTimeOffset previousEnd, DateTimeOffset start, DateTimeOffset end, DateTimeOffset now)
    {
        if (previousEnd <= now)
        {
            return TimeChangeProblems.Over;
        }

        var problems = TimeChangeProblems.None;
        if (end <= start)
        {
            problems |= TimeChangeProblems.EndBeforeStart;
        }

        if (start != previousStart)
        {
            if (previousStart <= now)
            {
                problems |= TimeChangeProblems.Started;
            }
            else if (start < now)
            {
                problems |= TimeChangeProblems.StartPast;
            }
        }

        if (end <= now)
        {
            problems |= TimeChangeProblems.EndPast;
        }

        return problems;
    }
}

[Flags]
public enum TimeChangeProblems
{
    None = 0,
    Over = 1,
    EndBeforeStart = 2,
    Started = 4,
    StartPast = 8,
    EndPast = 16,
}
