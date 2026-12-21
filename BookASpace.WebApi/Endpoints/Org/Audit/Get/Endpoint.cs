using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Audit.Get;

/// <summary>What has been done to the organization, the latest first, for its admins. People are named as they are now: somebody whose account was erased is a former member.</summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, AuditLog audit, MemberRepository members) : Endpoint<Request, List<Response>>
{
    public const int DefaultLimit = 50;
    public const int MaxLimit = 200;

    public override void Configure()
    {
        Get("/t/{slug}/audit");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var limit = Math.Clamp(req.Limit ?? DefaultLimit, 1, MaxLimit);
        var before = req.Before;

        var entries = await audit.ListLatestAsync(tenantId, before, limit, ct);

        var memberIds = entries.SelectMany(e => new[] { e.ActorMemberId, e.TargetType == "member" ? e.TargetId : null }).Where(id => id is not null).Select(id => id!.Value).Distinct().ToList();
        var names = await members.NamesAsync(tenantId, memberIds, ct);

        Person? Named(Guid? id) => id is { } known && names.TryGetValue(known, out var name) ? new Person { MemberId = known, DisplayName = name } : null;

        await Send.OkAsync(
            entries
                .Select(e => new Response
                {
                    Id = e.Id,
                    At = e.OccurredAt,
                    Actor = Named(e.ActorMemberId),
                    Action = e.Action,
                    Summary = e.Summary,
                    TargetType = e.TargetType,
                    TargetId = e.TargetId,
                    Target = e.TargetType == "member" ? Named(e.TargetId) : null,
                })
                .ToList(),
            ct
        );
    }
}
