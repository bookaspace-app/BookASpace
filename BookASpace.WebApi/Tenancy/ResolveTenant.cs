using FastEndpoints;
using FluentValidation.Results;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Data.Entities;
using SqlSugar;

namespace BookASpace.WebApi.Tenancy;

/// <summary>
/// Finds the organization in the address, and the member of it who is making the request, before anything else
/// in the endpoint runs. The endpoint is then only reached by an active member. It takes the organization
/// from <see cref="ITenantContext"/>, and does not take it from anything the caller sends.
/// </summary>
/// <remarks>
/// An endpoint for an organization has <c>/t/{slug}</c> at the start of its route and adds this in
/// <c>Configure</c>, with <c>PreProcessor&lt;ResolveTenant&gt;()</c>. <see cref="RequireAdmin"/> goes after it
/// when only admins can use the endpoint.
/// <para>
/// Someone who isn't a member, or has left, is told there is no such organization, the same as for one that
/// doesn't exist, so addresses can't be tried to find which do.
/// </para>
/// </remarks>
public sealed class ResolveTenant : IPreProcessor<object>
{
    public async Task PreProcessAsync(IPreProcessorContext<object> context, CancellationToken ct)
    {
        var http = context.HttpContext;
        var services = http.RequestServices;
        var response = http.Response;

        var account = await services.GetRequiredService<ICurrentAccount>().GetAsync(ct);
        if (account is null)
        {
            await response.SendUnauthorizedAsync(ct);
            return;
        }

        var sql = services.GetRequiredService<ISqlSugarClient>();
        var slug = http.Request.RouteValues["slug"] as string;
        var tenant = slug is null ? null : await sql.Queryable<Tenant>().FirstAsync(t => t.Slug == slug, ct);
        var accountId = account.Id;
        var member = tenant is null ? null : await FindMemberAsync(sql, tenant.Id, accountId, ct);

        if (tenant is null || member is null || member.Status == MemberStatus.Removed)
        {
            await response.SendNotFoundAsync(ct);
            return;
        }

        if (member.Status == MemberStatus.Pending)
        {
            await context.RefuseAsync("An admin has to let you in first.", "pending", ct);
            return;
        }

        if (member.Status == MemberStatus.Active && tenant.Status == TenantStatus.PendingDeletion)
        {
            await context.RefuseAsync("An admin asked for this organization to be deleted, and it can be restored until then.", "pending-deletion", ct);
            return;
        }

        if (member.Status != MemberStatus.Active || tenant.Status != TenantStatus.Active)
        {
            await context.RefuseAsync("This organization is not available.", "unavailable", ct);
            return;
        }

        services.GetRequiredService<TenantContext>().Set(tenant, member, account);
    }

    private static Task<TenantMember?> FindMemberAsync(ISqlSugarClient sql, Guid tenantId, Guid accountId, CancellationToken ct) =>
        sql.Queryable<TenantMember>().FirstAsync(m => m.TenantId == tenantId && m.AccountId == accountId, ct)!;
}

/// <summary>
/// A refusal that says why, in the form the rest of the API's errors are in, so that whoever reads it can tell it from a
/// session that has run out, which is a 403 with nothing in it.
/// </summary>
internal static class Refusals
{
    public static Task RefuseAsync(this IPreProcessorContext<object> context, string reason, string code, CancellationToken ct)
    {
        context.ValidationFailures.Add(new ValidationFailure(string.Empty, reason) { ErrorCode = code });
        return context.HttpContext.Response.SendErrorsAsync(context.ValidationFailures, StatusCodes.Status403Forbidden, cancellation: ct);
    }
}
