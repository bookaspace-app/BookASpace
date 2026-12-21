using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// A team that can book a facility that isn't available to everyone.
/// </summary>
[SugarTable("facility_teams")]
public class FacilityTeam
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid FacilityId { get; set; }

    [SugarColumn(IsPrimaryKey = true)]
    public Guid TeamId { get; set; }
}
