using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// A part of a tenant that facilities can be limited to, and whose members can manage each
/// other's bookings.
/// </summary>
[SugarTable("teams")]
public class Team
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    public Guid TenantId { get; set; }

    public string Name { get; set; } = null!;

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;
}
