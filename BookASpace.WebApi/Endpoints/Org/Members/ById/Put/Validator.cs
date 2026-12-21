using FastEndpoints;
using FluentValidation;

namespace BookASpace.WebApi.Endpoints.Org.Members.ById.Put;

public class Validator : MemberBodyValidator<Request>
{
    public Validator()
    {
        RuleFor(r => r.Membership).IsInEnum();
    }
}
