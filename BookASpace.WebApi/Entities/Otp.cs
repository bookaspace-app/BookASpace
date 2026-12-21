using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Entities;

public class Otp : Entity
{
    public string? Phone { get; set; }
    public string? Code { get; set; }
    public DateTimeOffset? CreatedAt { get; set; }

    public override string GetId() => Phone;
}
