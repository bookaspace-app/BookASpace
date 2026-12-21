using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Entities;

public class Roster : Entity
{
    public string? Name { get; set; }
    public string? TeamName { get; set; }
    public string? Phone { get; set; }

    public override string? GetId() => Phone;
}
