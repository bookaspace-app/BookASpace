using System.Net;
using BookASpace.WebApi.Entities;
using BookASpace.WebApi.Tests.Data;
using BookASpace.WebApi.Tests.Helpers;

namespace BookASpace.WebApi.Tests;

[ClassDataSource<DatabaseBookASpaceApiFactory>]
public class BookingCancelTests(DatabaseBookASpaceApiFactory factory)
{
    private DatabaseBookASpaceApiFactory Factory { get; } = factory;

    private async Task<Booking> AddBookingAsync(string userPhone = Users.Booker)
    {
        var start = new DateTimeOffset(DateTime.UtcNow.Date.AddDays(10), TimeSpan.Zero);
        var booking = new Booking
        {
            Id = Guid.NewGuid(),
            FacilityName = "Field",
            Title = "Section training",
            StartDateTime = start,
            EndDateTime = start.AddHours(2),
            UserPhone = userPhone,
        };
        await Factory.AddBookingAsync(booking);
        return booking;
    }

    private async Task<HttpResponseMessage> CancelAsync(string phone, Guid id)
    {
        using var client = Factory.CreateClientFor(phone);
        return await client.DeleteAsync($"/booking/{id}");
    }

    [Test]
    public async Task The_booker_can_cancel_their_booking()
    {
        var booking = await AddBookingAsync();

        var response = await CancelAsync(Users.Booker, booking.Id);

        await Assert.That(response).HasStatus(HttpStatusCode.NoContent);
        await Factory.AssertStoredBookingsAsync(0);
    }

    [Test]
    public async Task Someone_in_the_same_team_can_cancel_the_booking_and_the_booker_is_told_who()
    {
        var booking = await AddBookingAsync();

        var response = await CancelAsync(Users.SameTeam, booking.Id);

        await Assert.That(response).HasStatus(HttpStatusCode.NoContent);
        await Factory.AssertStoredBookingsAsync(0);

        var messages = await Factory.Telegram.WaitForMessagesAsync(3);
        var toBooker = await Assert.That(messages).HasSingleItem(m => m.ChatId == 1001);
        await Assert.That(toBooker.Text).Contains("CANCELLED");
        await Assert.That(toBooker.Text).Contains("Same Team");
        await Assert.That(toBooker.Text).Contains(booking.Id.ToString());
    }

    [Test]
    public async Task Other_teams_cannot_cancel_the_booking()
    {
        var booking = await AddBookingAsync();

        var response = await CancelAsync(Users.OtherTeam, booking.Id);

        await Assert.That(response).HasStatus(HttpStatusCode.Forbidden);
        await Factory.AssertStoredBookingsAsync(1);
        await Task.Delay(200);
        await Assert.That(Factory.Telegram.Messages).IsEmpty();
    }

    [Test]
    public async Task Cancelling_a_missing_booking_is_not_found()
    {
        var response = await CancelAsync(Users.Booker, Guid.NewGuid());

        await Assert.That(response).HasStatus(HttpStatusCode.NotFound);
    }

    [Test]
    public async Task Requires_a_signed_in_user()
    {
        var booking = await AddBookingAsync();
        using var anonymous = Factory.CreateClient();

        var response = await anonymous.DeleteAsync($"/booking/{booking.Id}");

        await Assert.That(response).HasStatus(HttpStatusCode.Unauthorized);
        await Factory.AssertStoredBookingsAsync(1);
    }
}
