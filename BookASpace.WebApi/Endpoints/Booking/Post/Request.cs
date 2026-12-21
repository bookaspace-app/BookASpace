namespace BookASpace.WebApi.Endpoints.Booking.Post;

public class Request
{
    public string? Title { get; set; }
    public string? Description { get; set; }
    public string? FacilityName { get; set; }
    public string? ContactName { get; set; }
    public string? ContactPhone { get; set; }
    public DateTimeOffset StartDateTime { get; set; }
    public DateTimeOffset EndDateTime { get; set; }
}
