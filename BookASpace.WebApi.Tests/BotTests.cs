using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using BookASpace.WebApi.Tests.Data;
using BookASpace.WebApi.Tests.Helpers;

namespace BookASpace.WebApi.Tests;

[ClassDataSource<DatabaseBookASpaceApiFactory>]
public class BotTests(DatabaseBookASpaceApiFactory factory)
{
    private const long OwnChatId = 9001;
    private const long SomeoneElsesId = 7777;

    private DatabaseBookASpaceApiFactory Factory { get; } = factory;

    /// <summary>The booker's Telegram chat ID, as stored.</summary>
    private string BookerChatId => Factory.TelegramChatIdOf(Users.Booker)!;

    /// <summary>
    /// A Telegram update in which <paramref name="sender"/> shares the booker's number from a chat.
    /// </summary>
    private static JsonObject ContactUpdate(
        long sender = OwnChatId,
        long? contactUserId = OwnChatId,
        string chatType = "private"
    )
    {
        var contact = new JsonObject { ["phone_number"] = $"+{Users.Booker}", ["first_name"] = "Booker" };
        if (contactUserId is { } userId)
        {
            contact["user_id"] = userId;
        }

        return new JsonObject
        {
            ["update_id"] = 1,
            ["message"] = new JsonObject
            {
                ["message_id"] = 1,
                ["date"] = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
                ["chat"] = new JsonObject { ["id"] = sender, ["type"] = chatType },
                ["from"] = new JsonObject { ["id"] = sender, ["is_bot"] = false, ["first_name"] = "Sender" },
                ["contact"] = contact,
            },
        };
    }

    private async Task<HttpResponseMessage> PostAsync(JsonObject update, string? secret = BookASpaceApiFactory.TelegramWebhookSecret)
    {
        using var client = Factory.CreateClient();
        using var request = new HttpRequestMessage(HttpMethod.Post, "/Bot") { Content = JsonContent.Create(update) };
        if (secret is not null)
        {
            request.Headers.Add("X-Telegram-Bot-Api-Secret-Token", secret);
        }

        return await client.SendAsync(request);
    }

    [Test]
    public async Task The_webhook_is_registered_with_the_secret_token()
    {
        using var _ = Factory.CreateClient();

        var registration = await Assert.That(Factory.Telegram.WebhookRegistrations).HasSingleItem();

        await Assert.That(registration["url"]!.GetValue<string>()).IsEqualTo("https://bookaspace.test/Bot");
        await Assert.That(registration["secret_token"]!.GetValue<string>()).IsEqualTo(BookASpaceApiFactory.TelegramWebhookSecret);
    }

    [Test]
    public async Task A_start_command_as_telegram_sends_it_is_accepted()
    {
        // Telegram marks /start with an entity type of "bot_command". Binding has to accept that,
        // or the webhook answers 400 and every later update waits behind it.
        var update = new JsonObject
        {
            ["update_id"] = 2,
            ["message"] = new JsonObject
            {
                ["message_id"] = 2,
                ["date"] = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
                ["chat"] = new JsonObject { ["id"] = OwnChatId, ["type"] = "private" },
                ["from"] = new JsonObject { ["id"] = OwnChatId, ["is_bot"] = false, ["first_name"] = "Sender" },
                ["text"] = "/start",
                ["entities"] = new JsonArray
                {
                    new JsonObject { ["offset"] = 0, ["length"] = 6, ["type"] = "bot_command" },
                },
            },
        };

        var response = await PostAsync(update);

        response.EnsureSuccessStatusCode();
        var messages = await Factory.Telegram.WaitForMessagesAsync(1);
        await Assert.That(messages[0].Text).Contains("Welcome");
    }

    [Test]
    public async Task Sharing_your_own_contact_links_the_chat()
    {
        var response = await PostAsync(ContactUpdate());

        response.EnsureSuccessStatusCode();
        await Assert.That(BookerChatId).IsEqualTo(OwnChatId.ToString());
        var messages = await Factory.Telegram.WaitForMessagesAsync(1);
        await Assert.That(messages[0].ChatId).IsEqualTo(OwnChatId);
        await Assert.That(messages[0].Text).Contains("successfully registered");
    }

    [Test]
    public async Task Updates_without_the_secret_token_are_rejected()
    {
        var before = BookerChatId;

        var response = await PostAsync(ContactUpdate(), secret: null);

        await Assert.That(response).HasStatus(HttpStatusCode.Unauthorized);
        await Assert.That(BookerChatId).IsEqualTo(before);
        await Assert.That(Factory.Telegram.Messages).IsEmpty();
    }

    [Test]
    public async Task Updates_with_the_wrong_secret_token_are_rejected()
    {
        var before = BookerChatId;

        var response = await PostAsync(ContactUpdate(), secret: "not-the-secret-0123456789");

        await Assert.That(response).HasStatus(HttpStatusCode.Unauthorized);
        await Assert.That(BookerChatId).IsEqualTo(before);
        await Assert.That(Factory.Telegram.Messages).IsEmpty();
    }

    [Test]
    public async Task Someone_elses_contact_cannot_be_linked()
    {
        var before = BookerChatId;

        // The sender shares a contact that belongs to a different Telegram user
        var response = await PostAsync(ContactUpdate(contactUserId: SomeoneElsesId));

        response.EnsureSuccessStatusCode();
        await Assert.That(BookerChatId).IsEqualTo(before);
        var messages = await Factory.Telegram.WaitForMessagesAsync(1);
        await Assert.That(messages[0].ChatId).IsEqualTo(OwnChatId);
        await Assert.That(messages[0].Text).Contains("share your own phone number");
    }

    [Test]
    public async Task A_contact_that_is_only_a_phone_number_cannot_be_linked()
    {
        var before = BookerChatId;

        // A contact typed into an address book isn't tied to a Telegram user, so it has no user ID
        var response = await PostAsync(ContactUpdate(contactUserId: null));

        response.EnsureSuccessStatusCode();
        await Assert.That(BookerChatId).IsEqualTo(before);
    }

    [Test]
    public async Task Contacts_shared_in_group_chats_cannot_be_linked()
    {
        var before = BookerChatId;

        var response = await PostAsync(ContactUpdate(chatType: "group"));

        response.EnsureSuccessStatusCode();
        await Assert.That(BookerChatId).IsEqualTo(before);
    }
}
