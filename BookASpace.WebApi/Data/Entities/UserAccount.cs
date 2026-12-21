using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// Someone who signs in, with the account Clerk keeps for them. It is made the first time they are seen, from
/// what their session token says, and belongs to no tenant: they are a member of one, or several, through
/// <see cref="TenantMember"/>.
/// </summary>
[SugarTable("accounts")]
public class UserAccount
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    /// <summary>Clerk's ID for them, the <c>sub</c> of their session token.</summary>
    public string ClerkUserId { get; set; } = null!;

    public string? Name { get; set; }

    public string? Email { get; set; }

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;

    /// <summary>When Clerk said the account was deleted. What they made is kept, without them in it.</summary>
    public DateTimeOffset? DeletedAt { get; set; }
}
