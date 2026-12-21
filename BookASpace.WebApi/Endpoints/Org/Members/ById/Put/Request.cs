using System.Text.Json.Serialization;

namespace BookASpace.WebApi.Endpoints.Org.Members.ById.Put;

/// <summary>Whether somebody is in the organization, which is all that is decided here about whether they can use it.</summary>
[JsonConverter(typeof(JsonStringEnumConverter))]
public enum MembershipState
{
    /// <summary>In. They are active if they have signed in, and otherwise wait as unclaimed until they do.</summary>
    In = 1,

    Removed = 2,
}

public class Request : MemberBody
{
    public Guid Id { get; set; }

    public MembershipState Membership { get; set; } = MembershipState.In;
}
