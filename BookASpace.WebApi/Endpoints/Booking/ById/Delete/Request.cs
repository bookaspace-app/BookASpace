using FastEndpoints;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Delete;

public class Request
{
    [RouteParam]
    public Guid Id { get; set; }
}
