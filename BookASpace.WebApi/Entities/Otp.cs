namespace BookASpace.WebApi.Entities;

public class Otp
{
    public string? Phone { get; set; }
    public string? Code { get; set; }
    public DateTimeOffset? CreatedAt { get; set; }

}
