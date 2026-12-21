using SqlSugar;

namespace BookASpace.WebApi.Data.Entities;

/// <summary>
/// Someone who can be named as a contact, whether or not they use the system.
/// </summary>
[SugarTable("roster_entries")]
public class RosterEntry
{
    [SugarColumn(IsPrimaryKey = true)]
    public Guid Id { get; set; }

    public Guid TenantId { get; set; }

    public string Name { get; set; } = null!;

    public string? TeamName { get; set; }

    /// <summary>In E.164 form.</summary>
    public string Phone { get; set; } = null!;
}
