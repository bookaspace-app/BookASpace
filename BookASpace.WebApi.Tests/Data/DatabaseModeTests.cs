using System.Net;
using System.Net.Http.Json;
using BookASpace.WebApi.Data.Entities;
using BookASpace.WebApi.Entities;
using BookASpace.WebApi.Outbox;
using BookASpace.WebApi.Tests.Fakes;
using BookASpace.WebApi.Tests.Helpers;
using Booking = BookASpace.WebApi.Entities.Booking;
using DataBooking = BookASpace.WebApi.Data.Entities.Booking;

namespace BookASpace.WebApi.Tests.Data;

/// <summary>
/// Booking with the phone number sign-in: everything is in the database, and Google is only asked anything to copy
/// bookings to a calendar that was connected.
/// </summary>
[ClassDataSource<DatabaseBookASpaceApiFactory>]
public class DatabaseModeTests(DatabaseBookASpaceApiFactory factory)
{
    private static readonly TimeSpan Singapore = TimeSpan.FromHours(8);

    private static DateTimeOffset Midnight(int daysFromNow)
    {
        var today = DateTimeOffset.UtcNow.ToOffset(Singapore);
        return new DateTimeOffset(today.Year, today.Month, today.Day, 0, 0, 0, Singapore).AddDays(daysFromNow);
    }

    [Test]
    public async Task Booking_without_a_calendar_asks_nothing_of_google()
    {
        using var client = factory.CreateClientFor(Users.Booker);

        (await client.GetAsync("/facility")).EnsureSuccessStatusCode();
        var created = await client.PostAsJsonAsync(
            "/booking",
            new
            {
                title = "Practice",
                facilityName = "Field",
                startDateTime = Midnight(3).AddHours(8),
                endDateTime = Midnight(3).AddHours(10),
                contactName = "Booker",
                contactPhone = "6591234567",
            }
        );
        await Assert.That(created).HasStatus(HttpStatusCode.Created);
        var id = (await created.Content.ReadFromJsonAsync<Booking>())!.Id;
        (await client.GetAsync("/booking")).EnsureSuccessStatusCode();
        (await client.PostAsJsonAsync($"/booking/{id}", new { title = "Practice session" })).EnsureSuccessStatusCode();
        (await client.DeleteAsync($"/booking/{id}")).EnsureSuccessStatusCode();

        await Assert.That(factory.Google.Requests).IsEmpty();
    }

    [Test]
    public async Task The_point_of_contact_is_kept_with_the_booking_and_the_booker_stays_theirs()
    {
        using var booker = factory.CreateClientFor(Users.Booker);
        var created = await booker.PostAsJsonAsync(
            "/booking",
            new
            {
                title = "Practice",
                facilityName = "Field",
                startDateTime = Midnight(3).AddHours(8),
                endDateTime = Midnight(3).AddHours(10),
                contactName = "Someone Else",
                contactPhone = "6598765432",
            }
        );
        var id = (await created.Content.ReadFromJsonAsync<Booking>())!.Id;

        // Someone in the same team changes it
        using var colleague = factory.CreateClientFor(Users.SameTeam);
        (await colleague.PostAsJsonAsync($"/booking/{id}", new { title = "Practice session", contactName = "Someone Else", contactPhone = "6598765432" }))
            .EnsureSuccessStatusCode();

        var row = factory.Db.Queryable<DataBooking>().Single(b => b.Id == id);
        var members = factory.Db.Queryable<TenantMember>().Where(m => m.TenantId == factory.TenantId).ToList();
        await Assert.That(row.ContactName).IsEqualTo("Someone Else");
        await Assert.That(row.ContactPhone).IsEqualTo("6598765432");
        await Assert.That(members.Single(m => m.Id == row.BookedByMemberId).DisplayName).IsEqualTo("Booker");
        await Assert.That(members.Single(m => m.Id == row.UpdatedByMemberId).DisplayName).IsEqualTo("Same Team");
        var listed = (await booker.GetFromJsonAsync<List<System.Text.Json.JsonElement>>("/booking"))!.Single();
        await Assert.That(listed.GetProperty("user").GetProperty("name").GetString()).IsEqualTo("Booker");
    }

    [Test]
    public async Task A_cancelled_booking_stays_in_the_database()
    {
        using var client = factory.CreateClientFor(Users.Booker);
        var created = await client.PostAsJsonAsync(
            "/booking",
            new
            {
                title = "Practice",
                facilityName = "Field",
                startDateTime = Midnight(3).AddHours(8),
                endDateTime = Midnight(3).AddHours(10),
            }
        );
        var id = (await created.Content.ReadFromJsonAsync<Booking>())!.Id;

        (await client.DeleteAsync($"/booking/{id}")).EnsureSuccessStatusCode();

        var row = factory.Db.Queryable<DataBooking>().Single(b => b.Id == id);
        await Assert.That(row.CancelledAt).IsNotNull();
        await Assert.That(await client.GetAsync($"/booking/{id}")).HasStatus(HttpStatusCode.NotFound);
    }

    [Test]
    public async Task A_telegram_outage_is_ridden_out_without_telling_anyone_twice()
    {
        factory.Telegram.FailingChatIds.Add(1003);
        using var client = factory.CreateClientFor(Users.Booker);

        var created = await client.PostAsJsonAsync(
            "/booking",
            new
            {
                title = "Practice",
                facilityName = "Field",
                startDateTime = Midnight(3).AddHours(8),
                endDateTime = Midnight(3).AddHours(10),
            }
        );
        await Assert.That(created).HasStatus(HttpStatusCode.Created);

        // The two whose chats work are told at once, and the message is put back to try the third again later
        await factory.Telegram.WaitForMessagesAsync(2);
        var tenantId = factory.TenantId;
        OutboxMessage? message = null;
        var deadline = DateTime.UtcNow.AddSeconds(10);
        while (DateTime.UtcNow < deadline && message?.LastError is null)
        {
            await Task.Delay(100);
            message = factory.Db.Queryable<OutboxMessage>().Single(m => m.TenantId == tenantId);
        }

        await Assert.That(message!.Status).IsEqualTo(OutboxStatus.Pending);
        await Assert.That(message.LastError).IsNotNull();
        await Assert.That(factory.Telegram.Messages.Select(m => m.ChatId)).IsEquivalentTo([1001L, 1002L]);

        factory.Telegram.FailingChatIds.Clear();
        factory.Db.Updateable<OutboxMessage>().SetColumns(m => new OutboxMessage { NextAttemptAt = DateTimeOffset.UtcNow.AddMinutes(-1) }).Where(m => m.TenantId == tenantId).ExecuteCommand();
        await factory.Telegram.WaitForMessagesAsync(3);
        await Task.Delay(500);

        // Each told once, including those told before it failed
        await Assert.That(factory.Telegram.Messages.Select(m => m.ChatId)).IsEquivalentTo([1001L, 1002L, 1003L]);
        await Assert.That(factory.Db.Queryable<OutboxMessage>().Single(m => m.TenantId == tenantId).Status).IsEqualTo(OutboxStatus.Done);
    }

    [Test]
    public async Task Bookings_are_copied_to_the_tenants_calendar_when_it_has_one()
    {
        factory.Db.Insertable(new CalendarConnection { Id = Guid.NewGuid(), TenantId = factory.TenantId, CalendarId = FakeGoogle.MainCalendar }).ExecuteCommand();
        using var client = factory.CreateClientFor(Users.Booker);

        var created = await client.PostAsJsonAsync(
            "/booking",
            new
            {
                title = "Practice",
                facilityName = "Field",
                startDateTime = Midnight(3).AddHours(8),
                endDateTime = Midnight(3).AddHours(10),
            }
        );
        var id = (await created.Content.ReadFromJsonAsync<Booking>())!.Id;

        await WaitForEventsAsync(1);
        var @event = factory.Google.Events(FakeGoogle.MainCalendar).Single();
        await Assert.That(@event["id"]!.GetValue<string>()).IsEqualTo(id.ToString("N"));
        await Assert.That(@event["summary"]!.GetValue<string>()).IsEqualTo("Alpha Practice");

        (await client.DeleteAsync($"/booking/{id}")).EnsureSuccessStatusCode();

        await WaitForEventsAsync(0);
    }

    private async Task WaitForEventsAsync(int count)
    {
        var deadline = DateTime.UtcNow.AddSeconds(10);
        while (factory.Google.Events(FakeGoogle.MainCalendar).Count != count && DateTime.UtcNow < deadline)
        {
            await Task.Delay(100);
        }

        await Assert.That(factory.Google.Events(FakeGoogle.MainCalendar).Count).IsEqualTo(count);
    }
}
