using BookASpace.WebApi.Tests.Data;

namespace BookASpace.WebApi.Tests;

/// <summary>Which apps a browser lets call the API: those in <c>Cors:AllowedOrigins</c>.</summary>
public class CorsTests
{
    [ClassDataSource<ProductionBookASpaceApiFactory>]
    public required ProductionBookASpaceApiFactory Factory { get; init; }

    [Test]
    [Arguments("https://bookaspace.app", true)]
    [Arguments("https://bookaspace.pages.dev", true)]
    [Arguments("https://0a1b2c3d.bookaspace.pages.dev", true)]
    [Arguments("https://other.pages.dev", false)]
    [Arguments("https://bookaspace.app.example.com", false)]
    [Arguments("http://localhost:3000", false)]
    public async Task Only_the_configured_origins_are_allowed(string origin, bool allowed)
    {
        using var client = Factory.CreateClient();
        using var request = new HttpRequestMessage(HttpMethod.Get, "/health");
        request.Headers.Add("Origin", origin);

        var response = await client.SendAsync(request);

        var header = response.Headers.TryGetValues("Access-Control-Allow-Origin", out var values) ? values.Single() : null;
        await Assert.That(header).IsEqualTo(allowed ? origin : null);
    }
}
