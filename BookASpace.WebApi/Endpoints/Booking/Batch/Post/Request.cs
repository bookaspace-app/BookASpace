using BookASpace.WebApi.Dtos;

namespace BookASpace.WebApi.Endpoints.Booking.Batch.Post;

public class Request
{
    public string? Title { get; set; }
    public string? Description { get; set; }
    public string? ContactName { get; set; }
    public string? ContactPhone { get; set; }
    public List<BookingSlot> Slots { get; set; } = [];
}
