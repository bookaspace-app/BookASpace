using FastEndpoints;
using BookASpace.WebApi.Dtos;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Facility.TimeSlots.Get;

public class Endpoint(
    IFacilityRepository facilityRepository,
    IUserRepository userRepository,
    IBookingService bookingService
) : Endpoint<Request, IEnumerable<TimeSlot>>
{
    public override void Configure()
    {
        Get("/facility/{name}/time-slots");
    }

    public override async Task HandleAsync(Request req, CancellationToken ct)
    {
        if (
            req.StartTime >= req.EndTime
            || req.StartTime.Minute % 30 != 0
            || req.EndTime.Minute % 30 != 0
        )
        {
            throw new Exception(
                "Either the start time is greater than end time, or the time values provided are not in the correct intervals."
            );
        }

        var facility = await facilityRepository.GetAsync(f => f.Name == req.Name, ct);

        var users = await userRepository.GetByPhoneAsync(ct);
        var bookings = await bookingService.ListAsync(ct);
        var overlapping = bookings
            .Where(b => b.FacilityName == facility.Name)
            .Where(b => b.StartDateTime <= req.EndTime && b.EndDateTime >= req.StartTime)
            .Select(booking => new BookingWithUser
            {
                Id = booking.Id,
                FacilityName = booking.FacilityName,
                Title = booking.Title,
                Description = booking.Description,
                ContactName = booking.ContactName,
                ContactPhone = booking.ContactPhone,
                StartDateTime = booking.StartDateTime,
                EndDateTime = booking.EndDateTime,
                User = users.GetValueOrDefault(booking.UserPhone ?? string.Empty),
            })
            .ToList();

        var current = req.StartTime;
        var slots = new List<TimeSlot>();
        do
        {
            var newCurrent = current;
            var newEnd = current.AddMinutes(30);
            current = current.AddMinutes(30);

            var overlaps = overlapping.SingleOrDefault(b =>
                b.StartDateTime < newEnd && b.EndDateTime > newCurrent
            );
            slots.Add(
                new TimeSlot
                {
                    StartDateTime = newCurrent,
                    EndDateTime = newEnd,
                    Booking = overlaps,
                }
            );
        } while (!ct.IsCancellationRequested && current < req.EndTime);

        await Send.OkAsync(slots, ct);
    }
}
