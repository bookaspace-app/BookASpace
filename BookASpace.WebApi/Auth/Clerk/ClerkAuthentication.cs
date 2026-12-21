using System.Security.Claims;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.Claims;
using BookASpace.WebApi.TelegramLinks;
using BookASpace.WebApi.Telemetry;
using BookASpace.WebApi.Tenancy;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.Extensions.Options;
using Microsoft.IdentityModel.Protocols;
using Microsoft.IdentityModel.Protocols.OpenIdConnect;
using Microsoft.IdentityModel.Tokens;

namespace BookASpace.WebApi.Auth.Clerk;

/// <summary>
/// Marks an endpoint that is for people who sign in with Clerk, which only exists when that is turned on, as
/// it needs the database and accounts to be there.
/// </summary>
[AttributeUsage(AttributeTargets.Class)]
public sealed class RequiresClerkAttribute : Attribute;

/// <summary>
/// Signing in with Clerk: the API accepts the session token the browser gets from Clerk as a bearer token,
/// and checks it against Clerk's keys.
/// </summary>
public static class ClerkAuthentication
{
    public const string Scheme = "Clerk";

    private const string HttpClientName = "clerk-jwks";

    public static bool IsEnabled(IConfiguration configuration) => configuration.GetSection("Clerk").Get<ClerkOptions>()?.Enabled == true;

    public static IServiceCollection AddClerkAuthentication(this IServiceCollection services, IConfiguration configuration)
    {
        services
            .AddOptions<ClerkOptions>()
            .Bind(configuration.GetSection("Clerk"))
            .Validate(
                options => !options.Enabled || options.AuthorizedParties.Count > 0,
                "Clerk:AuthorizedParties is required: the origins of the apps that may use a session token."
            )
            .Validate(
                options => !options.Enabled || Uri.TryCreate(options.Issuer, UriKind.Absolute, out var issuer) && issuer.Scheme == Uri.UriSchemeHttps,
                "Clerk:Issuer has to be the https address of Clerk's Frontend API."
            )
            .ValidateOnStart();
        services.AddHttpClient(HttpClientName);
        services.AddHttpContextAccessor();
        services.AddScoped<ICurrentAccount, CurrentAccount>();
        services.AddScoped<TenantContext>();
        services.AddScoped<ITenantContext>(sp => sp.GetRequiredService<TenantContext>());
        services.AddScoped<TenantBookings>();
        services.AddScoped<TenantQuotas>();
        services.AddScoped<TenantDeletions>();
        services.AddSingleton<TelegramBotIdentity>();
        services.AddScoped<TelegramLinker>();
        services.AddScoped<MemberClaims>();
        services.AddScoped<AccountErasure>();
        services.AddScoped<MemberPromotions>();
        services.Configure<TenantLimits>(configuration.GetSection("Limits"));

        services.AddAuthentication().AddJwtBearer(Scheme, _ => { });
        services
            .AddOptions<JwtBearerOptions>(Scheme)
            .Configure<IHttpClientFactory, IOptions<ClerkOptions>>(
                (jwt, httpClientFactory, clerk) =>
                {
                    var options = clerk.Value;
                    var issuer = options.Issuer!.TrimEnd('/');

                    // A key is not looked for in the claims, so a token can't make one up
                    jwt.MapInboundClaims = false;
                    jwt.SaveToken = false;
                    jwt.ConfigurationManager = new ClerkConfigurationManager(issuer, options, httpClientFactory.CreateClient(HttpClientName));
                    jwt.TokenValidationParameters = new TokenValidationParameters
                    {
                        ValidateIssuer = true,
                        ValidIssuer = issuer,
                        // Clerk session tokens have no audience: the app they are for is their azp
                        ValidateAudience = false,
                        ValidateLifetime = true,
                        RequireExpirationTime = true,
                        RequireSignedTokens = true,
                        ValidateIssuerSigningKey = true,
                        // Whatever a token says its algorithm is, only this one is accepted, which rules out "none"
                        ValidAlgorithms = [SecurityAlgorithms.RsaSha256],
                        ClockSkew = TimeSpan.FromSeconds(30),
                        NameClaimType = "name",
                        AuthenticationType = Scheme,
                    };
                    jwt.Events = new JwtBearerEvents
                    {
                        OnTokenValidated = context =>
                        {
                            var azp = context.Principal?.FindFirstValue("azp");
                            if (azp is null || !options.AuthorizedParties.Contains(azp, StringComparer.OrdinalIgnoreCase))
                            {
                                BookASpaceMetrics.AuthFailures.Add(1, new KeyValuePair<string, object?>("reason", "azp"));
                                context.Fail("The token was not issued to this app.");
                            }
                            else if (context.Principal?.FindFirstValue("sub") is not { Length: > 0 })
                            {
                                BookASpaceMetrics.AuthFailures.Add(1, new KeyValuePair<string, object?>("reason", "subject"));
                                context.Fail("The token is not for anyone.");
                            }

                            return Task.CompletedTask;
                        },
                        // A request with no token isn't a failure, so it isn't counted: this is for tokens that were sent and refused
                        OnAuthenticationFailed = context =>
                        {
                            BookASpaceMetrics.AuthFailures.Add(1, new KeyValuePair<string, object?>("reason", ReasonOf(context.Exception)));
                            return Task.CompletedTask;
                        },
                    };
                }
            );

        return services;
    }

    /// <summary>Why a token was refused, in a few words that are ours: what a token says is never what is counted.</summary>
    internal static string ReasonOf(Exception exception) =>
        exception switch
        {
            SecurityTokenExpiredException => "expired",
            SecurityTokenNotYetValidException => "not_yet_valid",
            // Before the signature, which it is a kind of
            SecurityTokenSignatureKeyNotFoundException => "unknown_key",
            SecurityTokenInvalidSignatureException => "signature",
            SecurityTokenInvalidIssuerException => "issuer",
            _ => "invalid",
        };

    /// <summary>Clerk's keys, fetched from its Frontend API and kept for an hour, or read from the settings.</summary>
    private sealed class ClerkConfigurationManager : IConfigurationManager<OpenIdConnectConfiguration>
    {
        private readonly string _issuer;
        private readonly IConfigurationManager<OpenIdConnectConfiguration>? _static;
        private readonly ConfigurationManager<JsonWebKeySet>? _keys;

        public ClerkConfigurationManager(string issuer, ClerkOptions options, HttpClient httpClient)
        {
            _issuer = issuer;
            if (!string.IsNullOrWhiteSpace(options.JwksJson))
            {
                _static = new StaticConfigurationManager<OpenIdConnectConfiguration>(Configuration(issuer, new JsonWebKeySet(options.JwksJson)));
                return;
            }

            _keys = new ConfigurationManager<JsonWebKeySet>(
                options.JwksUrl ?? $"{issuer}/.well-known/jwks.json",
                new JwksRetriever(),
                new HttpDocumentRetriever(httpClient) { RequireHttps = true }
            )
            {
                AutomaticRefreshInterval = TimeSpan.FromHours(1),
                // A token signed with a key that isn't there asks for the keys again, but not more than this often
                RefreshInterval = TimeSpan.FromSeconds(30),
            };
        }

        public async Task<OpenIdConnectConfiguration> GetConfigurationAsync(CancellationToken cancel)
        {
            if (_static is not null)
            {
                return await _static.GetConfigurationAsync(cancel);
            }

            return Configuration(_issuer, await _keys!.GetConfigurationAsync(cancel));
        }

        public void RequestRefresh()
        {
            _static?.RequestRefresh();
            _keys?.RequestRefresh();
        }

        private static OpenIdConnectConfiguration Configuration(string issuer, JsonWebKeySet keys)
        {
            var configuration = new OpenIdConnectConfiguration { Issuer = issuer, JsonWebKeySet = keys };
            foreach (var key in keys.GetSigningKeys())
            {
                configuration.SigningKeys.Add(key);
            }

            return configuration;
        }
    }

    private sealed class JwksRetriever : IConfigurationRetriever<JsonWebKeySet>
    {
        public async Task<JsonWebKeySet> GetConfigurationAsync(string address, IDocumentRetriever retriever, CancellationToken cancel) =>
            new(await retriever.GetDocumentAsync(address, cancel));
    }
}
