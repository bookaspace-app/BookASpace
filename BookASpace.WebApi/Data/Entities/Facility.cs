using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

[SugarIndex("UX_Facility_TenantId_Name", nameof(TenantId), OrderByType.Asc, nameof(Name), OrderByType.Asc, IsUnique = true)]
public class Facility
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    public Guid TenantId { get; set; }

    [SugarColumn(Length = 100)]
    public string Name { get; set; } = null!;

    /// <summary>What kind of facility it is, which facilities are grouped by when choosing one.</summary>
    [SugarColumn(ColumnName = "Group", Length = 100, IsNullable = true)]
    public string? Category { get; set; }

    /// <summary>Whether every team can book it. When false, only the teams in <see cref="FacilityTeamAccess"/> can.</summary>
    public bool AvailableToAll { get; set; }
}
