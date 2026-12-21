using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// The Telegram chat a person gets their notifications in, across every organization they are in. It is linked from
/// the app: the person asks for a link, and opening it in Telegram tells the bot which account it is for (see
/// <see cref="TelegramLinkToken"/>).
/// </summary>
[SugarTable("telegram_links")]
public class TelegramLink
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid AccountId { get; set; }

    public string ChatId { get; set; } = null!;

    public DateTimeOffset LinkedAt { get; set; } = DateTimeOffset.UtcNow;
}
