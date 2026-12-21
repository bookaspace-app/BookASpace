using FastEndpoints;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.Roster.Get;

public class Endpoint(IRosterRepository roster)
    : EndpointWithoutRequest<IEnumerable<Entities.Roster>>
{
    public override void Configure()
    {
        Get("/Roster");
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        await Send.OkAsync((await roster.GetListAsync(ct)).DistinctBy(n => n.Phone), ct);
    }
}
