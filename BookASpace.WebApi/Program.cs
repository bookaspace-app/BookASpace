using System.IO.Compression;
using BookASpace.WebApi;
using FastEndpoints;
using FastEndpoints.Security;
using FastEndpoints.Swagger;
using BookASpace.WebApi.Auth.Clerk;
using BookASpace.WebApi.Bookings;
using BookASpace.WebApi.CalendarSync;
using BookASpace.WebApi.Data;
using BookASpace.WebApi.Data.Repositories;
using BookASpace.WebApi.Endpoints.Org.Bookings;
using BookASpace.WebApi.Endpoints.Auth;
using BookASpace.WebApi.Events;
using BookASpace.WebApi.Health;
using BookASpace.WebApi.Middleware;
using BookASpace.WebApi.Notifications;
using BookASpace.WebApi.Options;
using BookASpace.WebApi.Outbox;
using BookASpace.WebApi.Repository;
using BookASpace.WebApi.RateLimiting;
using BookASpace.WebApi.Repository.Database;
using BookASpace.WebApi.Telemetry;
using BookASpace.WebApi.Tenancy;
using Microsoft.AspNetCore.DataProtection;
using Microsoft.AspNetCore.ResponseCompression;
using Microsoft.Extensions.Options;
using OpenTelemetry.Metrics;
using Scalar.AspNetCore;
using SqlSugar;
using Telegram.Bot;

var builder = WebApplication.CreateBuilder(args);

builder.AddServiceDefaults();

#region Options

builder
    .Services.AddOptions<GoogleOptions>()
    .Bind(builder.Configuration.GetSection("Google"))
    .Validate(options => !string.IsNullOrWhiteSpace(options.ServiceAccountJsonCredential));

builder
    .Services.AddOptions<TelegramOptions>()
    .Bind(builder.Configuration.GetSection("Telegram"))
    .Validate(
        options =>
            !string.IsNullOrWhiteSpace(options.Token)
            && !string.IsNullOrWhiteSpace(options.WebhookUrl)
            && TelegramOptions.IsValidWebhookSecret(options.WebhookSecret),
        "Telegram:Token, Telegram:WebhookUrl and Telegram:WebhookSecret are required. "
            + "The secret must be 16-256 characters of A-Z, a-z, 0-9, '_' or '-'."
    );

#endregion

#region Services

builder
    .Services.AddAuthenticationCookie(
        validFor: TimeSpan.FromDays(1),
        options =>
        {
            options.Cookie.Name = "bookaspace_session";
            if (!builder.Environment.IsProduction())
                return;

            options.Cookie.Domain = ".bookaspace.app";
            options.Cookie.SecurePolicy = CookieSecurePolicy.Always;
        }
    )
    .AddAuthorization();

// Auth cookies are encrypted with the Data Protection key ring, which by default lives inside the
// container and is regenerated on every redeploy, logging everyone out. Point this at a persistent
// volume to keep sessions across deploys.
var dataProtectionKeysPath = builder.Configuration["DataProtection:KeysPath"];
if (!string.IsNullOrWhiteSpace(dataProtectionKeysPath))
{
    builder
        .Services.AddDataProtection()
        .SetApplicationName("BookASpace.WebApi")
        .PersistKeysToFileSystem(new DirectoryInfo(dataProtectionKeysPath));
}

builder
    .Services.AddHttpClient<TelegramBotClient>("tgwebhook")
    .AddTypedClient(
        (httpClient, sp) =>
            new TelegramBotClient(
                sp.GetRequiredService<IOptions<TelegramOptions>>().Value.Token,
                httpClient
            )
    );

builder.Services.AddGoogleCalendar();

// Everything is kept in the database
if (builder.Configuration.GetConnectionString("db") is not { Length: > 0 } databaseConnectionString)
{
    throw new InvalidOperationException("ConnectionStrings:db is required: everything is kept in the database.");
}

// Singleton on purpose: SqlSugarScope already scopes a client per request. Hosted services are
// started on this context, so they go through SqlSugarContext. Using this client directly would share it.
builder.Services.AddSingleton<ISqlSugarClient>(_ =>
    SqlSugarClientFactory.Create(databaseConnectionString)
);

// A version that can't reach the database isn't ready to take over from the one that is running
builder.Services.AddHealthChecks().AddCheck<DatabaseHealthCheck>("database");

// How many messages are waiting to be sent, and how many organizations and people there are. Sampled on a timer for the metrics.
builder.Services.Configure<DatabaseGaugesOptions>(builder.Configuration.GetSection("Metrics:DatabaseGauges"));
builder.Services.AddHostedService<DatabaseGaugesService>();

// Counters and timers from BookASpaceMetrics. Exported wherever OTEL_EXPORTER_OTLP_ENDPOINT points, once the meter is named here.
builder.Services.AddOpenTelemetry().WithMetrics(metrics => metrics.AddMeter(BookASpaceMetrics.MeterName));

builder.Services.AddSingleton<BackgroundPublisher>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<BackgroundPublisher>());

builder.Services.AddScoped<TraceIdMiddleware>();
builder.Services.AddScoped<ReadOnlyMiddleware>();
builder.Services.AddSingleton<OtpAttemptTracker>();
// Bookings, users, facilities, the roster and login codes, for the endpoints of the phone number sign-in, are those of the
// tenant named by Storage:TenantSlug
builder.Services.AddSingleton<DefaultTenant>();
builder.Services.AddScoped<IUserRepository, DatabaseUserRepository>();
builder.Services.AddScoped<IFacilityRepository, DatabaseFacilityRepository>();
builder.Services.AddScoped<IRosterRepository, DatabaseRosterRepository>();
builder.Services.AddScoped<IOtpRepository, DatabaseOtpRepository>();
builder.Services.AddScoped<IBookingService, DatabaseBookingService>();

// Work that runs after a change is saved, such as telling people about it. It is written in the same
// transaction as the change, so the events the endpoints publish are turned off.
builder.Services.Configure<EventOptions>(options => options.Enabled = false);
builder.Services.Configure<OutboxOptions>(builder.Configuration.GetSection("Outbox"));
builder.Services.AddSingleton<OutboxSignal>();
builder.Services.AddSingleton<OutboxDispatcher>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<OutboxDispatcher>());
builder.Services.AddSingleton<TelegramThrottle>();
builder.Services.AddScoped<IOutboxHandler, TelegramBookingNotifier>();
builder.Services.AddScoped<IOutboxHandler, CalendarBookingSync>();
// What admins do to an organization, such as connecting its calendar, is written down, with Clerk or without
builder.Services.AddScoped<AuditLog>();
builder.Services.AddScoped<Database>();
builder.Services.AddScoped<TenantRepository>();
builder.Services.AddScoped<TeamRepository>();
builder.Services.AddScoped<MemberRepository>();
builder.Services.AddScoped<FacilityRepository>();
builder.Services.AddScoped<InviteRepository>();
builder.Services.AddScoped<BookingViews>();
builder.Services.AddScoped<CalendarConnector>();
builder.Services.Configure<CalendarSyncOptions>(builder.Configuration.GetSection("CalendarSync"));
builder.Services.AddHostedService<CalendarReconciler>();

// Signing in with Clerk, alongside the Telegram code and cookie that are still what the app uses. Whoever
// signs in becomes an account, which belongs to no organization until they are a member of one
if (ClerkAuthentication.IsEnabled(builder.Configuration))
{
    builder.Services.AddClerkAuthentication(builder.Configuration);
}

// Endpoints for people signed in with Clerk are registered only when Clerk is on. They need accounts.
var clerkEnabled = ClerkAuthentication.IsEnabled(builder.Configuration);
builder.Services.AddFastEndpoints(options =>
    options.Filter = type => clerkEnabled || !Attribute.IsDefined(type, typeof(RequiresClerkAttribute))
);
builder.Services.SwaggerDocument(options =>
{
    options.EndpointFilter = ep => ep.EndpointTags?.Contains("Telegram") is false or null;
    options.DocumentSettings = settings => settings.SchemaSettings.SchemaNameGenerator = new OpenApiSchemaNames();
});

// Booking lists grow with every booking and compress well
builder.Services.AddResponseCompression(options =>
{
    options.EnableForHttps = true;
    options.Providers.Add<BrotliCompressionProvider>();
    options.Providers.Add<GzipCompressionProvider>();
    options.MimeTypes = ["application/json", "application/problem+json"];
});
builder.Services.Configure<BrotliCompressionProviderOptions>(options =>
    options.Level = CompressionLevel.Fastest
);
builder.Services.Configure<GzipCompressionProviderOptions>(options =>
    options.Level = CompressionLevel.Fastest
);

builder.Services.AddCors(options =>
{
    options.AddDefaultPolicy(policy =>
    {
        if (builder.Environment.IsDevelopment())
        {
            policy.WithOrigins("http://localhost:3000");
            policy.WithOrigins("https://*.asse.devtunnels.ms");
        }
        else
        {
            policy.WithOrigins("https://*.3sib-bookaspace.pages.dev");
            policy.WithOrigins("https://3sib-bookaspace.pages.dev");
            policy.WithOrigins("https://bookaspace.app");
        }

        policy
            .AllowCredentials()
            .AllowAnyHeader()
            .AllowAnyMethod()
            .SetIsOriginAllowedToAllowWildcardSubdomains();
    });
});

#endregion

// Behind a proxy such as Coolify's, the address and scheme a request came with are the proxy's, and the client's are in
// headers that are only believed from a proxy that is in a private range
builder.Services.AddTrustedForwardedHeaders(builder.Configuration);
builder.Services.AddBookASpaceRateLimiting(builder.Configuration);

var app = builder.Build();

// A version whose migrations haven't been applied yet should fail here, before it takes any traffic. The
// migrator applies them, see BookASpace.DbMigrator
if (app.Configuration.GetValue("Startup:ValidateDatabaseSchema", true))
{
    var pending = DatabaseMigrations.Pending(databaseConnectionString);
    if (pending.Count > 0)
    {
        throw new InvalidOperationException(
            "The database is missing migrations that this version needs. Apply them with BookASpace.DbMigrator before starting the API: "
                + string.Join(", ", pending)
        );
    }

    app.Logger.LogInformation("Database migrations are up to date.");

    if (!DatabaseMigrations.ServerIsUtc(databaseConnectionString))
    {
        throw new InvalidOperationException("The database server's time zone must be UTC: it stamps updated_at with its own clock. Set time_zone to '+00:00' on the server.");
    }
}

await using (var scope = app.Services.CreateAsyncScope())
{
    var client = scope.ServiceProvider.GetRequiredService<TelegramBotClient>();
    var options = scope.ServiceProvider.GetRequiredService<IOptions<TelegramOptions>>();
    await client.SetWebhook(
        options.Value.WebhookUrl,
        secretToken: options.Value.WebhookSecret
    );
}

// First. Later middleware should see the client's address. Before this, the address is the proxy's.
app.UseForwardedHeaders();

app.UseMiddleware<TraceIdMiddleware>();
app.UseMiddleware<ReadOnlyMiddleware>();

app.UseResponseCompression();

app.UseCors();

app.UseAuthentication();
app.UseAuthorization();

// After authorization. Some limits follow the person authorization identified, and some follow the address.
app.UseRateLimiter();

app.UseFastEndpoints(config =>
{
    // Roles and statuses carry JsonStringEnumConverter on the enum. A converter registered here
    // applies first and would also take Telegram's enums, so a /start update (entity type
    // "bot_command") fails to bind and the webhook answers 400.
    config.Errors.UseProblemDetails(c =>
    {
        c.IndicateErrorCode = true;
    });
});
app.UseSwaggerGen(config =>
{
    config.Path = "/openapi/{documentName}.json";
});

app.MapDefaultEndpoints();
app.MapScalarApiReference();

await app.RunAsync();
