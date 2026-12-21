using BookASpace.WebApi.Dtos;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.Post;

public class Request : BookingBody
{
    /// <summary>What to book. More than one is booked together: all of them, or none if any can't be.</summary>
    public List<Slot> Slots { get; set; } = [];
}

public class Slot
{
    public Guid FacilityId { get; set; }

    public DateTimeOffset StartDateTime { get; set; }

    public DateTimeOffset EndDateTime { get; set; }
}
