using BookASpace.WebApi.Data.Entities;

namespace BookASpace.WebApi.Endpoints.Invites.ByToken.Accept.Post;

public class Response
{
    public required string Slug { get; init; }

    public required string OrganizationName { get; init; }

    /// <summary><c>Pending</c> until an admin lets them in, or <c>Active</c>.</summary>
    public required MemberStatus Status { get; init; }
}
