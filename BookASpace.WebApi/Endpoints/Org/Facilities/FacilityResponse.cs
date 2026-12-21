using FluentValidation;
using BookASpace.WebApi.Data.Entities;
using SqlSugar;
using DataFacility = BookASpace.WebApi.Data.Entities.Facility;

namespace BookASpace.WebApi.Endpoints.Org.Facilities;

public class FacilityResponse
{
    public required Guid Id { get; init; }

    public required string Name { get; init; }

    public string? Category { get; init; }

    public required bool AvailableToAll { get; init; }

    /// <summary>The teams that can book it, when it isn't available to everyone.</summary>
    public required List<Guid> TeamIds { get; init; }

    public static FacilityResponse From(DataFacility facility, IEnumerable<Guid> teamIds) =>
        new()
        {
            Id = facility.Id,
            Name = facility.Name,
            Category = facility.Category,
            AvailableToAll = facility.AvailableToAll,
            TeamIds = teamIds.Order().ToList(),
        };

    /// <summary>
    /// Whether all of the teams are the organization's own. Anything else would be a facility open to a team in
    /// another organization, which would then see it.
    /// </summary>
    public static async Task<bool> AllTeamsAreInAsync(ISqlSugarClient sql, Guid tenantId, IReadOnlyCollection<Guid> teamIds, CancellationToken ct)
    {
        if (teamIds.Count == 0)
        {
            return true;
        }

        var ids = teamIds.ToList();
        var known = await sql.Queryable<Data.Entities.Team>().Where(u => u.TenantId == tenantId && ids.Contains(u.Id)).CountAsync(ct);
        return known == ids.Count;
    }
}

/// <summary>What is sent to make or change a facility.</summary>
public class FacilityBody
{
    public string Name { get; set; } = string.Empty;

    public string? Category { get; set; }

    public bool AvailableToAll { get; set; }

    public List<Guid> TeamIds { get; set; } = [];
}

public class FacilityBodyValidator<T> : FastEndpoints.Validator<T>
    where T : FacilityBody
{
    public FacilityBodyValidator()
    {
        RuleFor(r => r.Name).Must(name => name.Trim().Length is >= 1 and <= 100).WithMessage("The name has to be between 1 and 100 characters.");
        RuleFor(r => r.Category).Must(category => category is null || category.Trim().Length <= 100).WithMessage("The category can be up to 100 characters.");
        RuleFor(r => r.TeamIds).Must((body, ids) => !body.AvailableToAll || ids.Count == 0).WithMessage("A facility that is available to everyone has no teams to limit it to.");
    }
}
