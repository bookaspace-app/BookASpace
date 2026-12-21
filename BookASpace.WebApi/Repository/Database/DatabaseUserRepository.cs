using System.Linq.Expressions;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Entities;
using SqlSugar;
using User = BookASpace.WebApi.Entities.User;

namespace BookASpace.WebApi.Repository.Database;

/// <summary>
/// Users from the tenant's members, shaped the way the API has always shown them.
/// </summary>
public class DatabaseUserRepository(ISqlSugarClient sql, DefaultTenant tenant) : IUserRepository
{
    public async Task<List<User>> GetListAsync(CancellationToken cancellationToken = default)
    {
        var tenantId = await tenant.GetIdAsync(cancellationToken);
        var members = await sql.Queryable<TenantMember>()
            .Where(m => m.TenantId == tenantId && m.Status != MemberStatus.Removed)
            .OrderBy(m => m.CreatedAt)
            .ToListAsync(cancellationToken);
        var teams = await TeamNamesAsync(tenantId, cancellationToken);

        return members.Select(member => ToUser(member, teams)).ToList();
    }

    public async Task<Dictionary<string, User>> GetByPhoneAsync(CancellationToken cancellationToken = default)
    {
        var byPhone = new Dictionary<string, User>();
        foreach (var user in await GetListAsync(cancellationToken))
        {
            if (user.Phone is not null)
            {
                byPhone.TryAdd(user.Phone, user);
            }
        }

        return byPhone;
    }

    public async Task<User?> FindAsync(Expression<Func<User, bool>> predicate, CancellationToken cancellationToken = default)
    {
        return (await GetListAsync(cancellationToken)).SingleOrDefault(predicate.Compile());
    }

    public async Task<User> GetAsync(Expression<Func<User, bool>> predicate, CancellationToken cancellationToken = default)
    {
        return (await GetListAsync(cancellationToken)).Single(predicate.Compile());
    }

    public Task<User> InsertAsync(User entity, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    /// <summary>
    /// Saves what the API changes about a user: the Telegram chat, whether they are an admin, and who
    /// they hear about.
    /// </summary>
    public async Task<User> UpdateAsync(User entity, CancellationToken cancellationToken = default)
    {
        var tenantId = await tenant.GetIdAsync(cancellationToken);
        var phone = PhoneNumbers.ToStored(entity.Phone);
        var member = await sql.Queryable<TenantMember>()
            .FirstAsync(m => m.TenantId == tenantId && m.Phone == phone && m.Status != MemberStatus.Removed, cancellationToken);
        if (member is null)
        {
            throw new InvalidOperationException("The user is not a member.");
        }

        member.LegacyTelegramChatId = string.IsNullOrWhiteSpace(entity.TelegramChatId) ? null : entity.TelegramChatId;
        member.Role = entity.IsAdmin ? MemberRole.Admin : MemberRole.Member;
        member.NotificationScope = ToScope(entity.NotificationGroup);
        await sql.Updateable(member)
            .UpdateColumns(m => new { m.LegacyTelegramChatId, m.Role, m.NotificationScope })
            .ExecuteCommandAsync(cancellationToken);

        return entity;
    }

    public Task DeleteAsync(Expression<Func<User, bool>> predicate, CancellationToken cancellationToken = default) =>
        throw new NotImplementedException();

    private async Task<Dictionary<Guid, string>> TeamNamesAsync(Guid tenantId, CancellationToken cancellationToken)
    {
        var teams = await sql.Queryable<Data.Entities.Team>().Where(u => u.TenantId == tenantId).ToListAsync(cancellationToken);
        return teams.ToDictionary(u => u.Id, u => u.Name);
    }

    private static User ToUser(TenantMember member, Dictionary<Guid, string> teams) =>
        new()
        {
            TeamName = member.TeamId is { } teamId && teams.TryGetValue(teamId, out var team) ? team : null,
            Name = member.DisplayName,
            Phone = PhoneNumbers.ToApi(member.Phone),
            TelegramChatId = member.LegacyTelegramChatId,
            NotificationGroup = member.NotificationScope.ToString(),
            IsAdmin = member.Role == MemberRole.Admin,
        };

    private static NotificationScope ToScope(string? group) =>
        Enum.TryParse<NotificationScope>(group, ignoreCase: true, out var scope) ? scope : NotificationScope.None;
}
