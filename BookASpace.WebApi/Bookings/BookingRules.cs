using BookASpace.WebApi.Data.Entities;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Bookings;

/// <summary>Who can do what with bookings of an organization, and when they can start and end.</summary>
public static class BookingRules
{
    /// <summary>The longest title a booking can have, which is also the length of its column.</summary>
    public const int MaxTitleLength = 100;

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
}
