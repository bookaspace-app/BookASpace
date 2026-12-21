using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// A one-time token in the Telegram link a signed-in user opens to claim their imported member (see
/// <see cref="BookASpace.WebApi.Claims.MemberClaims"/>). Valid once, for 10 minutes; only its SHA-256 hash is stored.
/// </summary>
[SugarTable("member_claim_tokens")]
public class MemberClaimToken
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    /// <summary>The account that asked for the link, and that the claimed member is attached to.</summary>
    public Guid AccountId { get; set; }

    public Guid TenantId { get; set; }

    public string TokenHash { get; set; } = null!;

    public DateTimeOffset ExpiresAt { get; set; }

    public DateTimeOffset? UsedAt { get; set; }
}
