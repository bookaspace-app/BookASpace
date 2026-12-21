namespace BookASpace.WebApi.Endpoints.Auth.Verify.Post;

public class Request
{
    public string Phone { get; set; } = string.Empty;
    public string Code { get; set; } = string.Empty;
}
