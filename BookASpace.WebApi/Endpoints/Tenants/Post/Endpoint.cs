using FastEndpoints;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.RateLimiting;
using BookASpace.WebApi.Telemetry;
using Microsoft.AspNetCore.RateLimiting;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;
using Microsoft.Extensions.Options;

namespace BookASpace.WebApi.Endpoints.Tenants.Post;

/// <summary>Anyone signed in can make an organization, and becomes its admin.</summary>
[RequiresClerk]
public class Endpoint(ICurrentAccount currentAccount, TenantRepository tenants, MemberRepository members, Database database, IOptions<TenantLimits> limits, AuditLog audit) : Endpoint<Request, Response>
{
    public override void Configure()
    {
        Post("/tenants");
        AuthSchemes(ClerkAuthentication.Scheme);
        Options(x => x.RequireRateLimiting(RateLimitPolicies.CreateOrganization));
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var account = await currentAccount.GetAsync(ct);
        if (account is null)
        {
            await Send.UnauthorizedAsync(ct);
            return;
        }

        var slug = req.Slug;
        if (Slugs.IsReserved(slug))
        {
            AddError(r => r.Slug, "That address can't be used.", "slug-reserved");
            await Send.ErrorsAsync(StatusCodes.Status400BadRequest, ct);
            return;
        }

        var accountId = account.Id;
        var tenant = new Tenant
        {
            Id = Guid.NewGuid(),
            Slug = slug,
            Name = req.Name.Trim(),
            TimeZone = string.IsNullOrWhiteSpace(req.TimeZone) ? "UTC" : req.TimeZone.Trim(),
            DefaultCountryCode = string.IsNullOrWhiteSpace(req.DefaultCountryCode) ? "65" : req.DefaultCountryCode.Trim(),
            CreatedByAccountId = accountId,
        };
        var admin = new TenantMember
        {
            Id = Guid.NewGuid(),
            TenantId = tenant.Id,
            AccountId = accountId,
            DisplayName = MemberNames.Of(account) ?? "Admin",
            Role = MemberRole.Admin,
            Status = MemberStatus.Active,
        };

        try
        {
            using var tran = database.BeginTransaction();

            var made = await tenants.CountMadeByLockedAsync(accountId, ct);
            if (made >= limits.Value.MaxTenantsPerUser)
            {
                AddError($"You can make up to {limits.Value.MaxTenantsPerUser} organizations.", "tenant-limit");
                await Send.ErrorsAsync(StatusCodes.Status403Forbidden, ct);
                return;
            }

            await tenants.AddAsync(tenant, ct);
            await members.AddAsync(admin, ct);
            await audit.WriteAsync(tenant.Id, admin.Id, "tenant.created", "Made the organization.", "tenant", tenant.Id, ct);
            tran.Commit();
            BookASpaceMetrics.TenantsCreated.Add(1);
        }
        catch (Exception e) when (e.Message.Contains("Duplicate", StringComparison.OrdinalIgnoreCase))
        {
            AddError(r => r.Slug, "That address is taken.", "slug-taken");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        await Send.ResponseAsync(new Response { Slug = tenant.Slug, Name = tenant.Name, TimeZone = tenant.TimeZone }, StatusCodes.Status201Created, ct);
    }
}
