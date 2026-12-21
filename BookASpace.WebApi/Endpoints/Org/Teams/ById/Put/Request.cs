namespace BookASpace.WebApi.Endpoints.Org.Teams.ById.Put;

public class Request
{
    public Guid Id { get; set; }

    public string Name { get; set; } = string.Empty;
}
