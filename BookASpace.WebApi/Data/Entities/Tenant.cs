using System.Text.Json.Serialization;
using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// An organization that uses the system, such as a team. Everything else belongs to one.
/// </summary>
[SugarTable("tenants")]
public class Tenant
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    /// <summary>What identifies the tenant in URLs. Lower case letters, digits and hyphens.</summary>
    public string Slug { get; set; } = null!;

    public string Name { get; set; } = null!;

    /// <summary>An IANA time zone. Times are stored in UTC and shown, and validated, in this one.</summary>
    public string TimeZone { get; set; } = "Asia/Singapore";

    /// <summary>The calling code that phone numbers without one are taken to be in, without the plus.</summary>
    public string DefaultCountryCode { get; set; } = "65";

    /// <summary>The length of the smallest bookable slot. Bookings start and end on these.</summary>
    public int SlotMinutes { get; set; } = 30;

    public TenantStatus Status { get; set; } = TenantStatus.Active;

    /// <summary>When it can be deleted for good, if an admin has asked for that: until then it can be restored.</summary>
    public DateTimeOffset? DeleteAfter { get; set; }

    /// <summary>
    /// Whether someone who joins with an invite waits for an admin to let them in. On unless the tenant chooses
    /// otherwise, so a link that gets shared further than it should exposes nothing.
    /// </summary>
    public bool RequiresApproval { get; set; } = true;

    /// <summary>
    /// Whether members imported from the old version can still claim their rows with a Clerk account (see
    /// <see cref="BookASpace.WebApi.Claims.MemberClaims"/>). The importer turns it on; admins turn it off about three months after
    /// Cutover 2. It can never be turned back on from the app.
    /// </summary>
    public bool IsClaimingEnabled { get; set; }

    /// <summary>Who made it, when someone signed up and created it. Empty when it was carried over from before.</summary>
    public Guid? CreatedByAccountId { get; set; }

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;

    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.UtcNow;
}

[JsonConverter(typeof(JsonStringEnumConverter))]
public enum TenantStatus
{
    Active = 1,
    Suspended = 2,

    /// <summary>An admin asked for it to be deleted. It can't be used, and can be restored until <see cref="Tenant.DeleteAfter"/> has passed and it has been purged.</summary>
    PendingDeletion = 3,
}
