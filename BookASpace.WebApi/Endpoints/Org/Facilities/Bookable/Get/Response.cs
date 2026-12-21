namespace BookASpace.WebApi.Endpoints.Org.Facilities.Bookable.Get;

public class Response
{
    public required Guid Id { get; init; }

    public required string Name { get; init; }

    public string? Category { get; init; }
}
