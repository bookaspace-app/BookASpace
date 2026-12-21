using DataTeam = BookASpace.WebApi.Data.Entities.Team;

namespace BookASpace.WebApi.Endpoints.Org.Teams;

public class TeamResponse
{
    public required Guid Id { get; init; }

    public required string Name { get; init; }

    public static TeamResponse From(DataTeam team) => new() { Id = team.Id, Name = team.Name };
}
