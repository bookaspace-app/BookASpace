using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// The code last sent to sign in with a phone number. Goes away with signing in by phone number.
/// </summary>
[SugarTable("login_codes")]
public class LoginCode
{
    /// <summary>In E.164 form.</summary>
    [SugarColumn(IsPrimaryKey = true)]
    public string Phone { get; set; } = null!;

    /// <summary>A hash of the code, so the code itself is never kept.</summary>
    public string CodeHash { get; set; } = null!;

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;
}
