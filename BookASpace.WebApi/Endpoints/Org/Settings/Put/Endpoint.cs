using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Tenancy;
using SqlSugar;

namespace BookASpace.WebApi.Endpoints.Org.Settings.Put;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql, AuditLog audit) : Endpoint<Request, Get.Response>
{
    public override void Configure()
    {
        Put("/t/{slug}/settings");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var id = tenantContext.Tenant.Id;
        var claimEnabled = req.ClaimingEnabled ?? tenantContext.Tenant.ClaimingEnabled;
        if (claimEnabled && !tenantContext.Tenant.ClaimingEnabled)
        {
            AddError(r => r.ClaimingEnabled!, "Claiming places can be turned off, and not on again.", "claim-cannot-enable");
            await Send.ErrorsAsync(StatusCodes.Status400BadRequest, ct);
            return;
        }

        var name = req.Name.Trim();
        var timeZone = req.TimeZone.Trim();
        var countryCode = req.DefaultCountryCode.Trim();
        await sql.Updateable<Tenant>()
            .SetColumns(t => new Tenant
            {
                Name = name,
                TimeZone = timeZone,
                DefaultCountryCode = countryCode,
                SlotMinutes = req.SlotMinutes,
                RequireApproval = req.RequireApproval,
                ClaimingEnabled = claimEnabled,
            })
            .Where(t => t.Id == id)
            .ExecuteCommandAsync(ct);

        var before = tenantContext.Tenant;
        var changes = new (bool Changed, string What)[]
        {
            (name != before.Name, "name"),
            (timeZone != before.TimeZone, "time zone"),
            (countryCode != before.DefaultCountryCode, "calling code"),
            (req.SlotMinutes != before.SlotMinutes, "shortest booking"),
            (req.RequireApproval != before.RequireApproval, "whether people who join wait to be let in"),
            (claimEnabled != before.ClaimingEnabled, "claiming places from the previous version"),
        }
            .Where(c => c.Changed)
            .Select(c => c.What)
            .ToList();
        if (changes.Count > 0)
        {
            await audit.WriteAsync(id, tenantContext.Member.Id, "settings.changed", $"Changed the settings: {string.Join(", ", changes)}.", "tenant", id, ct);
        }

        await Send.OkAsync(
            new Get.Response
            {
                Name = name,
                TimeZone = timeZone,
                DefaultCountryCode = countryCode,
                SlotMinutes = req.SlotMinutes,
                RequireApproval = req.RequireApproval,
                ClaimingEnabled = claimEnabled,
            },
            ct
        );
    }
}
