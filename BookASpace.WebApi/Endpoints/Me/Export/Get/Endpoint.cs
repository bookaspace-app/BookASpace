using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.TelegramLinks;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.RateLimiting;
using Microsoft.AspNetCore.RateLimiting;

namespace BookASpace.WebApi.Endpoints.Me.Export.Get;

/// <summary>
/// Everything that is kept about the person signed in, to keep: who they are here, the organizations they are in, and what they
/// booked. A copy of it, as a file to download, is theirs to ask for. It is limited, as it takes some finding.
/// </summary>
[RequiresClerk]
public class Endpoint(ICurrentAccount currentAccount, TelegramLinker telegram, MemberRepository memberRepository, TenantRepository tenantRepository, TeamRepository teamRepository, FacilityRepository facilityRepository, TenantBookings bookings) : EndpointWithoutRequest<Response>
{
    public override void Configure()
    {
        Get("/me/export");
        AuthSchemes(ClerkAuthentication.Scheme);
        Options(x => x.RequireRateLimiting(RateLimitPolicies.Export));
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var account = await currentAccount.GetAsync(ct);
        if (account is null)
        {
            await Send.UnauthorizedAsync(ct);
            return;
        }

        var accountId = account.Id;
        var link = await telegram.FindAsync(accountId, ct);
        var members = await memberRepository.ListOfAccountAsync(accountId, includeRemoved: true, ct);
        var memberIds = members.Select(m => m.Id).ToList();
        var tenantIds = members.Select(m => m.TenantId).Distinct().ToList();

        var tenants = await tenantRepository.ListAsync(tenantIds, ct);
        var teams = (await teamRepository.ListOfAsync(tenantIds, ct)).ToDictionary(t => t.Key, t => t.Value.Name);
        var facilities = (await facilityRepository.ListOfAsync(tenantIds, ct)).ToDictionary(f => f.Key, f => f.Value.Name);
        var made = await bookings.ListMadeByAsync(memberIds, ct);
        var touched = await bookings.ListChangedByAsync(memberIds, ct);

        string SlugOf(Guid tenantId) => tenants.TryGetValue(tenantId, out var tenant) ? tenant.Slug : string.Empty;
        string? FacilityOf(Guid id) => facilities.GetValueOrDefault(id);

        HttpContext.Response.Headers.ContentDisposition = "attachment; filename=\"my-data.json\"";
        await Send.OkAsync(
            new Response
            {
                GeneratedAt = DateTimeOffset.UtcNow,
                Account = new AccountData { Id = account.Id, Name = account.Name, Email = account.Email, CreatedAt = account.CreatedAt },
                Telegram = new TelegramData { Linked = link is not null, ChatId = link?.ChatId, LinkedAt = link?.LinkedAt },
                Memberships = members
                    .Where(m => tenants.ContainsKey(m.TenantId))
                    .Select(m => new MembershipData
                    {
                        OrganizationSlug = tenants[m.TenantId].Slug,
                        OrganizationName = tenants[m.TenantId].Name,
                        MemberId = m.Id,
                        DisplayName = m.DisplayName,
                        Phone = m.Phone,
                        TeamName = m.TeamId is { } team ? teams.GetValueOrDefault(team) : null,
                        Role = m.Role,
                        Status = m.Status,
                        NotificationScope = m.NotificationScope,
                        JoinedAt = m.CreatedAt,
                    })
                    .OrderBy(m => m.OrganizationName)
                    .ToList(),
                Bookings = made
                    .Select(b => new BookingData
                    {
                        OrganizationSlug = SlugOf(b.TenantId),
                        Id = b.Id,
                        Facility = FacilityOf(b.FacilityId),
                        Start = b.StartsAt,
                        End = b.EndsAt,
                        Title = b.Title,
                        Description = b.Description,
                        ContactName = b.ContactName,
                        ContactPhone = b.ContactPhone,
                        MadeAt = b.CreatedAt,
                        CancelledAt = b.CancelledAt,
                    })
                    .ToList(),
                OthersBookingsTheyChanged = touched
                    .Select(b => new ChangeData
                    {
                        OrganizationSlug = SlugOf(b.TenantId),
                        Id = b.Id,
                        Facility = FacilityOf(b.FacilityId),
                        Start = b.StartsAt,
                        End = b.EndsAt,
                        What = b.CancelledByMemberId is { } by && memberIds.Contains(by) ? "cancelled" : "changed",
                    })
                    .ToList(),
            },
            ct
        );
    }
}
