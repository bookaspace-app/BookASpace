using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Tenancy;
using SqlSugar;
using DataUnit = BookASpace.WebApi.Data.Entities.Unit;

namespace BookASpace.WebApi.Endpoints.Org.Units.ById.Put;

[RequiresClerk]
public class Endpoint(ITenantContext tenantContext, ISqlSugarClient sql, AuditLog audit) : Endpoint<Request, UnitResponse>
{
    public override void Configure()
    {
        Put("/t/{slug}/Units/{id}");
        AuthSchemes(ClerkAuthentication.Scheme);
        PreProcessor<ResolveTenant>();
        PreProcessor<RequireAdmin>();
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        var tenantId = tenantContext.Tenant.Id;
        var id = req.Id;
        var name = req.Name.Trim();
        var unit = await sql.Queryable<DataUnit>().FirstAsync(u => u.Id == id && u.TenantId == tenantId, ct);
        if (unit is null)
        {
            await Send.NotFoundAsync(ct);
            return;
        }

        try
        {
            await sql.Updateable<DataUnit>().SetColumns(u => new DataUnit { Name = name }).Where(u => u.Id == id && u.TenantId == tenantId).ExecuteCommandAsync(ct);
        }
        catch (Exception e) when (e.IsDuplicate())
        {
            AddError(r => r.Name, "There is a unit with that name already.", "unit-exists");
            await Send.ErrorsAsync(StatusCodes.Status409Conflict, ct);
            return;
        }

        if (unit.Name != name)
        {
            await audit.WriteAsync(tenantId, tenantContext.Member.Id, "unit.renamed", $"Renamed the unit {unit.Name} to {name}.", "unit", id, ct);
        }

        unit.Name = name;
        await Send.OkAsync(UnitResponse.From(unit), ct);
    }
}
