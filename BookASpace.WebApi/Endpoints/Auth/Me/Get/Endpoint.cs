using FastEndpoints;
using FastEndpoints.Security;
using BookASpace.WebApi.Entities;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Auth.Me.Get;

public class Endpoint(IUserRepository userRepository) : EndpointWithoutRequest<User>
{
    public override void Configure()
    {
        Get("/Auth/Me");
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        var phone = User.ClaimValue("Phone");
        var user = await userRepository.GetAsync(u => u.Phone == phone, ct);
        await Send.OkAsync(user, ct);
    }
}
