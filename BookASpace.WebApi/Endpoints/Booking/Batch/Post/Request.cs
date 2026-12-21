using BookASpace.WebApi.Dtos;

namespace BookASpace.WebApi.Endpoints.Booking.Batch.Post;

public class Request : BookingBody
{
    public List<BookingSlot> Slots { get; set; } = [];
}
