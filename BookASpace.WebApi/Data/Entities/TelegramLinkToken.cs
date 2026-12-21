using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// The token in the link a person opens in Telegram to link their chat. There is one at a time for each account, and it
/// is gone once it is used.
/// </summary>
[SugarTable("telegram_link_tokens")]
public class TelegramLinkToken
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid AccountId { get; set; }

    /// <summary>SHA-256 of the token, in lower case hex.</summary>
    public string TokenHash { get; set; } = null!;

    public DateTimeOffset ExpiresAt { get; set; }
}
