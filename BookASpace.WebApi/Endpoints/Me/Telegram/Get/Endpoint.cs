using FastEndpoints;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.TelegramLinks;

namespace BookASpace.WebApi.Endpoints.Me.Telegram.Get;

[RequiresClerk]
public class Endpoint(ICurrentAccount currentAccount, TelegramLinker linker) : EndpointWithoutRequest<Response>
{
    public override void Configure()
    {
        Get("/me/telegram");
        AuthSchemes(ClerkAuthentication.Scheme);
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var account = await currentAccount.GetAsync(ct);
        if (account is null)
        {
            await Send.UnauthorizedAsync(ct);
            return;
        }

        var status = await linker.GetAsync(account.Id, ct);
        await Send.OkAsync(new Response { Linked = status.Linked, LinkedAt = status.LinkedAt }, ct);
    }
}
