using BookASpace.WebApi.Tests.Data;

namespace BookASpace.WebApi.Tests.Helpers;

public static class StoredBookingAssertions
{
    /// <summary>That this many bookings are stored, so a booking that is meant to be gone, or to be there, is.</summary>
    public static async Task AssertStoredBookingsAsync(this DatabaseBookASpaceApiFactory factory, int expected) =>
        await Assert.That(factory.StoredBookingCount).IsEqualTo(expected);
}
