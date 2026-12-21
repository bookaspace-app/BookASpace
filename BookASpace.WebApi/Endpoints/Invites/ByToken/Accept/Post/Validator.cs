using FastEndpoints;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Invites.ByToken.Accept.Post;

public class Validator : Validator<Request>
{
    public Validator()
    {
        RuleFor(r => r.DisplayName).MaximumLength(200);
    }
}
