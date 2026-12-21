using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Entities;

public class Booking : Entity<Guid>
{
    public DateTimeOffset? StartDateTime { get; set; }
    public DateTimeOffset? EndDateTime { get; set; }
    public string? Title { get; set; }
    public string? Description { get; set; }
    public string? ContactName { get; set; }
    public string? ContactPhone { get; set; }

    public string? FacilityName { get; set; }
    public string? UserPhone { get; set; }

    /// <summary>
    /// A copy that can be changed without affecting this booking.
    /// </summary>
    public Booking Clone() => (Booking)MemberwiseClone();
}
