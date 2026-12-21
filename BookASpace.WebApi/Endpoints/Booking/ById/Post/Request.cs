using FastEndpoints;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Post;

public class Request
{
    [RouteParam]
    public Guid Id { get; set; }

    public string? Title { get; set; }
    public string? Description { get; set; }
    public string? ContactName { get; set; }
    public string? ContactPhone { get; set; }

    /// <summary>
    /// New start of the booking. Leave both times out to keep the current time slot.
    /// </summary>
    public DateTimeOffset? StartDateTime { get; set; }

    /// <summary>
    /// New end of the booking. Leave both times out to keep the current time slot.
    /// </summary>
    public DateTimeOffset? EndDateTime { get; set; }
}
