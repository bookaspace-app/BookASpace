using BookASpace.WebApi.Entities;

namespace BookASpace.WebApi.Dtos;

public class BookingWithUser
{
    public Guid Id { get; set; }
    public string? FacilityName { get; set; }
    public string? Title { get; set; }
    public string? Description { get; set; }
    public string? ContactName { get; set; }
    public string? ContactPhone { get; set; }
    public DateTimeOffset? StartDateTime { get; set; }
    public DateTimeOffset? EndDateTime { get; set; }

    public User? User { get; set; }
}
