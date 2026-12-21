using System.ComponentModel.DataAnnotations;

namespace BookASpace.WebApi.Options;

public class TelegramOptions
{
    [Required]
    public string Token { get; set; } = null!;

    [Required]
    public string WebhookUrl { get; set; } = null!;

    /// <summary>
    /// Sent to Telegram when registering the webhook and echoed back on every update in the
    /// <c>X-Telegram-Bot-Api-Secret-Token</c> header, so the bot endpoint can tell Telegram apart
    /// from anyone else who can reach it. Telegram only accepts A-Z, a-z, 0-9, '_' and '-' in it. At least 16 characters
    /// keeps it from being guessable.
    /// </summary>
    [Required]
    [RegularExpression("^[A-Za-z0-9_-]{16,256}$", ErrorMessage = "The secret must be 16-256 characters of A-Z, a-z, 0-9, '_' or '-'.")]
    public string WebhookSecret { get; set; } = null!;

    /// <summary>
    /// The bot's username, without the @, that the link for connecting Telegram to an account opens. Asked of Telegram
    /// when it is first needed if left out.
    /// </summary>
    public string? BotUsername { get; set; }
}
