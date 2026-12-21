namespace BookASpace.WebApi.Endpoints.Org.Calendar.Confirm.Post;

public class Request
{
    /// <summary>The code written into the calendar.</summary>
    public string Code { get; set; } = string.Empty;
}