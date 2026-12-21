using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// A team that can book a facility that isn't available to everyone.
/// </summary>
[SugarIndex("UX_FacilityUnitAccess_FacilityId_UnitId", nameof(FacilityId), OrderByType.Asc, nameof(TeamId), OrderByType.Asc, IsUnique = true)]
[SugarTable("FacilityUnitAccess")]
public class FacilityTeamAccess
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    public Guid TenantId { get; set; }

    public Guid FacilityId { get; set; }

    [SugarColumn(ColumnName = "UnitId")]
    public Guid TeamId { get; set; }
}
