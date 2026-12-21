using NJsonSchema.Generation;

namespace BookASpace.WebApi;

/// <summary>
/// Names the schemas of the OpenAPI document after the endpoint's folder and the type, so a client has
/// <c>OrgGetResponse</c> and not <c>BookASpaceWebApiEndpointsOrgGetResponse</c>.
/// </summary>
internal sealed class OpenApiSchemaNames : ISchemaNameGenerator
{
    private static readonly HashSet<string> Left = ["BookASpace", "WebApi", "Endpoints", "Data", "Entities", "Dtos", "FastEndpoints"];

    public string Generate(Type type) => string.Concat(type.Namespace?.Split('.').Where(part => !Left.Contains(part)) ?? []) + NameOf(type);

    private static string NameOf(Type type)
    {
        var name = type.Name.Split('`')[0];
        if (type.IsGenericType)
        {
            name += "Of" + string.Concat(type.GenericTypeArguments.Select(NameOf));
        }

        return type.DeclaringType is null ? name : NameOf(type.DeclaringType) + name;
    }
}
