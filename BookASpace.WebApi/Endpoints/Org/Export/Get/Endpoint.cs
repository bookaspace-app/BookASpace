using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.RateLimiting;
using BookASpace.WebApi.Tenancy;
using Microsoft.AspNetCore.RateLimiting;

namespace BookASpace.WebApi.Endpoints.Org.Export.Get;

/// <summary>
/// A copy of everything an organization has, to keep, for its admins: who is in it, and every booking. It is the organization's own,
/// and it is limited and written in its history, as it has the phone numbers of everyone in it.
/// </summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, TeamRepository teamRepository, FacilityRepository facilityRepository, MemberRepository memberRepository, InviteRepository inviteRepository, TenantBookings bookingRepository, AuditLog audit) : EndpointWithoutRequest<Response>
{
    public override void Configure()
    {
        Get("/t/{slug}/export");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
        Options(x => x.RequireRateLimiting(RateLimitPolicies.Export));
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var tenant = tenantContext.Tenant;
        var tenantId = tenant.Id;

        var teams = await teamRepository.ListAsync(tenantId, ct);
        var facilities = await facilityRepository.ListAsync(tenantId, ct);
        var access = await facilityRepository.TeamAccessAsync(tenantId, ct);
        var members = await memberRepository.ListAsync(tenantId, includeRemoved: true, ct);
        var bookings = await bookingRepository.ListEveryAsync(tenantId, ct);
        var invites = await inviteRepository.ListAsync(tenantId, ct);
        var history = await audit.ListAsync(tenantId, ct);

        // Taking a copy of everybody's phone numbers is something to be able to see was done, and by whom
        await audit.WriteAsync(tenantId, tenantContext.Member.Id, "tenant.exported", "Downloaded a copy of the organization's data.", "tenant", tenantId, ct);

        HttpContext.Response.Headers.ContentDisposition = $"attachment; filename=\"{tenant.Slug}-data.json\"";
        await Send.OkAsync(
            new Response
            {
                GeneratedAt = DateTimeOffset.UtcNow,
                Organization = new OrganizationData
                {
                    Slug = tenant.Slug,
                    Name = tenant.Name,
                    TimeZone = tenant.TimeZone,
                    DefaultCountryCode = tenant.DefaultCountryCode,
                    SlotMinutes = tenant.SlotMinutes,
                    RequireApproval = tenant.RequiresApproval,
                    CreatedAt = tenant.CreatedAt,
                },
                Teams = teams.Select(u => new TeamData { Id = u.Id, Name = u.Name }).ToList(),
                Facilities = facilities.Select(f => new FacilityData { Id = f.Id, Name = f.Name, Category = f.Category, AvailableToAll = f.IsAvailableToAll, TeamIds = access[f.Id].ToList() }).ToList(),
                Members = members
                    .Select(m => new MemberData
                    {
                        Id = m.Id,
                        DisplayName = m.DisplayName,
                        Phone = m.Phone,
                        TeamId = m.TeamId,
                        Role = m.Role,
                        Status = m.Status,
                        NotificationScope = m.NotificationScope,
                        HasAccount = m.AccountId is not null,
                        CreatedAt = m.CreatedAt,
                    })
                    .ToList(),
                Bookings = bookings
                    .Select(b => new BookingData
                    {
                        Id = b.Id,
                        FacilityId = b.FacilityId,
                        Start = b.StartsAt,
                        End = b.EndsAt,
                        Title = b.Title,
                        Description = b.Description,
                        ContactName = b.ContactName,
                        ContactPhone = b.ContactPhone,
                        BookedByMemberId = b.BookedByMemberId,
                        UpdatedByMemberId = b.UpdatedByMemberId,
                        TeamId = b.TeamId,
                        BatchId = b.BatchId,
                        Revision = b.Revision,
                        CreatedAt = b.CreatedAt,
                        UpdatedAt = b.UpdatedAt,
                        CancelledAt = b.CancelledAt,
                        CancelledByMemberId = b.CancelledByMemberId,
                    })
                    .ToList(),
                Invites = invites.Select(i => new InviteData { Id = i.Id, Role = i.Role, TeamId = i.TeamId, ExpiresAt = i.ExpiresAt, MaxUses = i.MaxUses, Uses = i.Uses, RevokedAt = i.RevokedAt, CreatedAt = i.CreatedAt }).ToList(),
                History = history.Select(e => new AuditData { At = e.OccurredAt, ActorMemberId = e.ActorMemberId, Action = e.Action, Summary = e.Summary, TargetType = e.TargetType, TargetId = e.TargetId }).ToList(),
            },
            ct
        );
    }
}
