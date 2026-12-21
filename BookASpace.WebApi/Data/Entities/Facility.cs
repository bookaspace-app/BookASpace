using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

[SugarTable("facilities")]
public class Facility
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    public Guid TenantId { get; set; }

    public string Name { get; set; } = null!;

    /// <summary>What kind of facility it is, which facilities are grouped by when choosing one.</summary>
    public string? Category { get; set; }

    /// <summary>Whether every team can book it. When false, only the teams in <see cref="FacilityTeamAccess"/> can.</summary>
    public bool IsAvailableToAll { get; set; }

    public DateTimeOffset CreatedAt { get; set; } = DateTimeOffset.UtcNow;

    public DateTimeOffset UpdatedAt { get; set; } = DateTimeOffset.UtcNow;
}
