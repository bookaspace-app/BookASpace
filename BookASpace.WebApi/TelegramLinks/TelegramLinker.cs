using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Options;
using BookASpace.WebApi.Telemetry;
using BookASpace.WebApi.Tenancy;
using Microsoft.Extensions.Options;
using SqlSugar;
using Telegram.Bot;

namespace BookASpace.WebApi.TelegramLinks;

/// <summary>The bot's own name, which the link opens, kept once it is known.</summary>
public sealed class TelegramBotIdentity
{
    private string? _username;

    public async Task<string> UsernameAsync(TelegramBotClient bot, IOptions<TelegramOptions> options, CancellationToken ct)
    {
        if (_username is not null)
        {
            return _username;
        }

        var configured = options.Value.BotUsername;
        return _username = string.IsNullOrWhiteSpace(configured) ? (await bot.GetMe(ct)).Username ?? throw new InvalidOperationException("The bot has no username.") : configured.TrimStart('@');
    }
}

/// <summary>Links a person's account to a Telegram chat, with a link that can be used once, and for a few minutes.</summary>
public sealed class TelegramLinker(ISqlSugarClient sql, TelegramBotClient bot, IOptions<TelegramOptions> options, TelegramBotIdentity identity)
{
    public static readonly TimeSpan TokenLifetime = TimeSpan.FromMinutes(10);

    public sealed record Started(string Token, string Url, DateTimeOffset ExpiresAt);

    public sealed record Status(bool Linked, DateTimeOffset? LinkedAt);

    /// <summary>A link to open in Telegram. It replaces one that hasn't been used, and doesn't touch the chat that is linked already until it is.</summary>
    public async Task<Started> StartAsync(Guid accountId, CancellationToken ct)
    {
        var token = InviteTokens.Generate();
        var hash = InviteTokens.Hash(token);
        var expiresAt = DateTimeOffset.UtcNow.Add(TokenLifetime);

        var updated = await SetTokenAsync(accountId, hash, expiresAt, ct);
        if (updated == 0)
        {
            try
            {
                await sql.Insertable(new TelegramLinkToken { AccountId = accountId, TokenHash = hash, ExpiresAt = expiresAt }).ExecuteCommandAsync(ct);
            }
            catch (Exception e) when (e.IsDuplicate())
            {
                // Asked twice at the same moment, and the other made the row
                await SetTokenAsync(accountId, hash, expiresAt, ct);
            }
        }

        var username = await identity.UsernameAsync(bot, options, ct);
        return new Started(token, $"https://t.me/{username}?start={token}", expiresAt);
    }

    public Task<TelegramLink?> FindAsync(Guid accountId, CancellationToken ct) => sql.Queryable<TelegramLink>().FirstAsync(l => l.AccountId == accountId, ct)!;

    public async Task<Status> GetAsync(Guid accountId, CancellationToken ct)
    {
        var link = await FindAsync(accountId, ct);
        return new Status(link is not null, link?.LinkedAt);
    }

    public async Task UnlinkAsync(Guid accountId, CancellationToken ct)
    {
        await sql.Deleteable<TelegramLink>().Where(l => l.AccountId == accountId).ExecuteCommandAsync(ct);
        await sql.Deleteable<TelegramLinkToken>().Where(t => t.AccountId == accountId).ExecuteCommandAsync(ct);
    }

    /// <summary>
    /// Links the chat to whoever asked for the token, if it is one that is waiting and hasn't run out, and the token
    /// can't be used again. A chat is one person's: if it was linked to another account, that one is unlinked.
    /// </summary>
    /// <returns>The name of the account, or null if the token was no good.</returns>
    public async Task<string?> CompleteAsync(string token, string chatId, CancellationToken ct)
    {
        var hash = InviteTokens.Hash(token);
        var now = DateTimeOffset.UtcNow;
        Guid accountId;

        try
        {
            using var tran = sql.Ado.UseTran();
            var waiting = await sql.Queryable<TelegramLinkToken>().Where(t => t.TokenHash == hash && t.ExpiresAt > now).TranLock(DbLockType.Wait).FirstAsync(ct);
            if (waiting is null)
            {
                return null;
            }

            accountId = waiting.AccountId;
            await sql.Deleteable<TelegramLink>().Where(l => l.ChatId == chatId || l.AccountId == accountId).ExecuteCommandAsync(ct);
            await sql.Insertable(new TelegramLink { AccountId = accountId, ChatId = chatId, LinkedAt = now }).ExecuteCommandAsync(ct);
            await sql.Deleteable<TelegramLinkToken>().Where(t => t.AccountId == accountId).ExecuteCommandAsync(ct);
            tran.CommitTran();
            BookASpaceMetrics.TelegramLinked.Add(1);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            // Another chat was being linked to this chat at the same moment: try again
            return null;
        }

        var account = await sql.Queryable<UserAccount>().FirstAsync(a => a.Id == accountId, ct);
        return account?.Name ?? account?.Email ?? "your account";
    }

    /// <summary>
    /// Connects the chat to the account for notifications, unless the account already has a chat connected or another
    /// account has this chat. Used after a claim, where the chat has just proved who the user is.
    /// </summary>
    public async Task LinkIfNoneAsync(Guid accountId, string chatId, CancellationToken ct)
    {
        try
        {
            if (await sql.Queryable<TelegramLink>().AnyAsync(l => l.ChatId == chatId || l.AccountId == accountId, ct))
            {
                return;
            }

            await sql.Insertable(new TelegramLink { AccountId = accountId, ChatId = chatId, LinkedAt = DateTimeOffset.UtcNow }).ExecuteCommandAsync(ct);
            BookASpaceMetrics.TelegramLinked.Add(1);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            // Another account connected this chat at the same moment, and keeps it
        }
    }

    private Task<int> SetTokenAsync(Guid accountId, string hash, DateTimeOffset expiresAt, CancellationToken ct) =>
        sql.Updateable<TelegramLinkToken>().SetColumns(t => new TelegramLinkToken { TokenHash = hash, ExpiresAt = expiresAt }).Where(t => t.AccountId == accountId).ExecuteCommandAsync(ct);
}
