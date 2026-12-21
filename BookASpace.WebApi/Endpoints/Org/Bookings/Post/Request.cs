using BookASpace.WebApi.Endpoints.Org.Bookings;
namespace BookASpace.WebApi.Endpoints.Org.Bookings.Post;

public class Request
{
    public string? Title { get; set; }

    public string? Description { get; set; }

    /// <summary>Who to contact about the booking, as it is to be written on it.</summary>
    public string? ContactName { get; set; }

    public string? ContactPhone { get; set; }

    /// <summary>What to book. More than one is booked together: all of them, or none if any can't be.</summary>
    public List<Slot> Slots { get; set; } = [];
}

public class Slot
{
    public Guid FacilityId { get; set; }

    public DateTimeOffset StartDateTime { get; set; }

    public DateTimeOffset EndDateTime { get; set; }
}
