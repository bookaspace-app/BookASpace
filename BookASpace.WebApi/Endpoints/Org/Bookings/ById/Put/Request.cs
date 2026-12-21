using BookASpace.WebApi.Dtos;

namespace BookASpace.WebApi.Endpoints.Org.Bookings.ById.Put;

public class Request : BookingChangeBody
{
    public Guid Id { get; set; }
}
