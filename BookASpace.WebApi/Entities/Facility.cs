namespace BookASpace.WebApi.Entities;

public class Facility
{
    public string? Name { get; set; }
    public string? Category { get; set; }
    public List<string>? Scope { get; set; }


    public bool AvailableForAll => Scope?.Contains("All") ?? false;
}
