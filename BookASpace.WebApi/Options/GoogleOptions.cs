using System.ComponentModel.DataAnnotations;

namespace BookASpace.WebApi.Options;

public class GoogleOptions
{
    /// <summary>
    /// The service account, as its JSON key in base64, that bookings are copied to organizations' calendars as. A calendar is
    /// shared with its email to be connected.
    /// </summary>
    [Required]
    public string ServiceAccountJsonCredential { get; set; } = null!;
}
