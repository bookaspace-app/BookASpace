using BookASpace.WebApi.Dtos;

namespace BookASpace.WebApi.Endpoints.Booking.Post;

public class Request : BookingBody
{
    public string? FacilityName { get; set; }
    public DateTimeOffset StartDateTime { get; set; }
    public DateTimeOffset EndDateTime { get; set; }
}
