namespace BookASpace.WebApi.Dtos;

/// <summary>What a request to make or change a booking says about it, apart from when and where.</summary>
public class BookingBody
{
    public string? Title { get; set; }

    public string? Description { get; set; }

    /// <summary>Who to contact about the booking, as it is to be written on it.</summary>
    public string? ContactName { get; set; }

    public string? ContactPhone { get; set; }
}

/// <summary>A change to a booking: what it says and, if either time is given, when it is. Both times, or neither.</summary>
public class BookingChangeBody : BookingBody
{
    /// <summary>The new start. Leave both times out to keep the time it has.</summary>
    public DateTimeOffset? StartDateTime { get; set; }

    /// <summary>The new end. Leave both times out to keep the time it has.</summary>
    public DateTimeOffset? EndDateTime { get; set; }
}
