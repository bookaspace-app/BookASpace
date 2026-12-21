using BookASpace.WebApi.Data.Entities;

namespace BookASpace.WebApi.Data;

public static class TenantTimeZone
{
    /// <summary>
    /// The tenant's time zone, or UTC when the host doesn't know it, as with a minimal image with no time zone
    /// data. A missing zone still shows the right moments, in UTC, and does not stop the request.
    /// </summary>
    public static TimeZoneInfo Of(Tenant tenant) =>
        TimeZoneInfo.TryFindSystemTimeZoneById(tenant.TimeZone, out var zone) ? zone : TimeZoneInfo.Utc;
}
