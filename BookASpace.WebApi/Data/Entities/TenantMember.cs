using System.Text.Json.Serialization;
using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// Someone who belongs to a tenant, and the one bookings are made by. Until they sign in with an
/// account of their own <see cref="AccountId"/> is empty, which is how existing members are carried over.
/// </summary>
[SugarTable("members")]
public class TenantMember
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    public Guid TenantId { get; set; }

    /// <summary>The account they sign in with, once there is one.</summary>
    public Guid? AccountId { get; set; }

    public string DisplayName { get; set; } = null!;

    /// <summary>In E.164 form, such as +6591234567. Members can be reached, and until they have an account found, by it.</summary>
    public string? Phone { get; set; }

    public Guid? TeamId { get; set; }

    public MemberRole Role { get; set; } = MemberRole.Member;

    /// <summary>Whose bookings they hear about on Telegram.</summary>
    public NotificationScope NotificationScope { get; set; } = NotificationScope.None;

    public MemberStatus Status { get; set; } = MemberStatus.Active;

    /// <summary>The Telegram chat linked to the phone number, from before members had accounts.</summary>
    public string? LegacyTelegramChatId { get; set; }

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;

    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.UtcNow;
}

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum MemberRole
{
    Member = 1,
    Admin = 2,
}

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum NotificationScope
{
    None = 0,
    Team = 1,
    All = 2,
}

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum MemberStatus
{
    Active = 1,
    Pending = 2,
    Unclaimed = 3,
    Removed = 4,
}
