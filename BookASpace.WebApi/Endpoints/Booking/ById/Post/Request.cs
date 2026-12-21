using BookASpace.WebApi.Dtos;
using FastEndpoints;

namespace BookASpace.WebApi.Endpoints.Booking.ById.Post;

public class Request : BookingChangeBody
{
    [RouteParam]
    public Guid Id { get; set; }
}
