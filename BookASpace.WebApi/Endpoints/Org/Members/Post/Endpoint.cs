using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;

namespace BookASpace.WebApi.Endpoints.Org.Members.Post;

/// <summary>
/// Adds someone by phone number who hasn't signed in, such as a person carried over from before. They belong to the
/// organization from the moment they sign in and claim it, which is what an account still to be matched is for.
/// </summary>
[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, MemberRepository members, TeamRepository teams, TenantQuotas quotas, AuditLog audit) : Endpoint<Request, MemberResponse>
{
    public override void Configure()
    {
        Post("/t/{slug}/members");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenant = tenantContext.Tenant;
        var phone = MemberPhones.Normalize(req.Phone, tenant.DefaultCountryCode);
        if (phone is null)
        {
            AddError(r => r.Phone, "That is not a phone number.", "phone-invalid");
            await Send.ErrorsAsync(StatusCodes.Status400BadRequest, ct);
            return;
        }

        if (!await teams.ExistsAsync(tenant.Id, req.TeamId, ct))
        {
            AddError(r => r.TeamId!, "That isn't one of this organization's teams.", "team-unknown");
            await Send.ErrorsAsync(StatusCodes.Status400BadRequest, ct);
            return;
        }

        if (await quotas.CheckMemberAsync(tenant.Id, ct) is { } refusal)
        {
            AddError(refusal.Reason, refusal.Code);
            await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
            return;
        }

        var member = new TenantMember
        {
            Id = Guid.NewGuid(),
            TenantId = tenant.Id,
            DisplayName = req.DisplayName.Trim(),
            Phone = phone,
            TeamId = req.TeamId,
            Role = req.Role,
            NotificationScope = req.NotificationScope,
            Status = MemberStatus.Unclaimed,
        };

        try
        {
            await members.AddAsync(member, ct);
            await audit.WriteAsync(tenant.Id, tenantContext.Member.Id, "member.added", "Added a person by their phone number.", "member", member.Id, ct);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            AddError(r => r.Phone!, "Someone in this organization has that number already.", "phone-taken");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await Send.ResponseAsync(MemberResponse.From(member), StatusCodes.Status201Created, ct);
    }
}
