using FastEndpoints;
using BookASpace.WebApi.Repository;

namespace BookASpace.WebApi.Endpoints.NominalRoll.Get;

public class Endpoint(INominalRollRepository nominalRoll)
    : EndpointWithoutRequest<IEnumerable<Entities.NominalRoll>>
{
    public override void Configure()
    {
        Get("/NominalRoll");
    }

    public override async Task HandleAsync(CancellationToken ct)
    {
        await Send.OkAsync((await nominalRoll.GetListAsync(ct)).DistinctBy(n => n.Phone), ct);
    }
}
