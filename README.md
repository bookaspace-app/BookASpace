# BookASpace

Facility booking for organizations such as clubs and schools. People book facilities, admins manage teams, members and
invites, and everyone can be told about bookings on Telegram and in a Google Calendar. It is live at https://bookaspace.app.

## Architecture

* `BookASpace.WebApi`: the API (.NET 10, FastEndpoints), with the data in [TiDB](https://www.pingcap.com/tidb/) through SqlSugar.
* `BookASpace.DbMigrator`: applies the schema, and has the commands for running the system (`list-tenants`, `suspend`, and so on).
* `BookASpace.Importer`: copies a database of the old schema into the new one.
* `BookASpace.AppHost` and `BookASpace.ServiceDefaults`: run everything locally with Aspire.
* `BookASpace.WebApi.Tests`: the API's tests.
* `web/`: the web app (Nuxt), see [`web/README.md`](web/README.md).

Data access has one rule. SqlSugar is used in the repositories (`Data/Repositories`, one for each part of the data that
changes together) and in the services that own a workflow (bookings, the outbox, calendar sync, claims, Telegram links,
sign-in). Endpoints, validators and response builders never use it: they ask a repository or a service.

Work that follows a change, such as telling people about a booking, is written to the `outbox_messages` table in the same
transaction as the change. A background dispatcher does it later and tries again when it fails. A facility is never
booked twice, including by requests at the same moment. See [`docs/reference.md`](docs/reference.md) for how each part
behaves, and [`docs/adr/`](docs/adr/) for why it is built this way.

## Run it locally

You need .NET 10, Node.js with pnpm, Docker (for the database), a Telegram bot token, and a tunnel such as
[DevTunnel](https://learn.microsoft.com/azure/developer/dev-tunnels/) so that Telegram can reach the API.

```powershell
devtunnel create bookaspace -a -d "Facility Booking System";
devtunnel port create bookaspace -p 5204 --protocol http;
devtunnel host bookaspace;
```

Set the secrets, using the tunnel's URL:

```powershell
cd ./BookASpace.WebApi;
dotnet user-secrets set "Telegram:Token" "<YOUR_TOKEN_HERE>";
dotnet user-secrets set "Telegram:WebhookUrl" "<YOUR_DEVTUNNEL_HERE>/bot";
dotnet user-secrets set "Telegram:WebhookSecret" "<A_RANDOM_STRING>";
dotnet user-secrets set "Google:ServiceAccountJsonCredential" "<THE_KEY_IN_BASE64>";
```

`Telegram:WebhookSecret` is registered with Telegram and checked on every update to `/bot`. Use 16 to 256 characters of
`A-Z`, `a-z`, `0-9`, `_` or `-`, for example the output of `openssl rand -hex 32`. The Google key is a service account's
JSON key, in base64, and is used for the Google Calendars that organizations connect.

Start the AppHost. It runs TiDB in a container, applies the schema, and starts the API and the web app (on
http://localhost:3000). It prints a link to the Aspire dashboard.

```powershell
dotnet run --project ./BookASpace.AppHost/BookASpace.AppHost.csproj;
```

Or, with the [Aspire CLI](https://aspire.dev): `aspire run`.

## Configuration

Set these as environment variables (a `:` is `__`) or in user secrets. The API refuses to start without the database, the Telegram settings and `Storage:TenantSlug`.

| Setting | What it is |
| --- | --- |
| `ConnectionStrings:db` | The database, for example `Server=host;Port=4000;User ID=user;Password=...;Database=bookaspace;SslMode=VerifyFull`. |
| `Telegram:Token`, `Telegram:WebhookUrl`, `Telegram:WebhookSecret` | The bot, where Telegram sends updates, and the secret that proves an update is Telegram's. |
| `Storage:TenantSlug` | The organization that phone number sign-in belongs to. It has to exist. Development uses `demo`. |
| `Clerk:Issuer`, `Clerk:AuthorizedParties`, `Clerk:WebhookSecret` | Sign-in with Clerk: its Frontend API URL, the origins of the web app, and the secret for its webhooks. |
| `Cors:AllowedOrigins` | The origins that may call the API from a browser. `*.` wildcards are allowed in the host. |
| `Google:ServiceAccountJsonCredential` | The service account key, in base64, for Google Calendar. |
| `Telegram:BotUsername`, `Telegram:MessagesPerSecond` | The bot's name for links, and the send rate (25). |
| `DataProtection:KeysPath` | Where login cookie keys are kept. Use a persistent volume. |
| `Startup:ValidateDatabaseSchema` | `false` turns off the check that the database has every migration. |
| `Maintenance:ReadOnly` | `true` makes the API answer 503 to anything that changes data. |
| `Limits:*`, `RateLimits:*` | What an organization can have, and how often things can be done. |
| `ForwardedHeaders:*` | Which proxies are trusted for the client's address. |
| `Outbox:*`, `CalendarSync:Interval`, `Metrics:DatabaseGauges:Interval` | Background work. |
| `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_EXPORTER_OTLP_HEADERS`, `OTEL_SERVICE_NAME` | Where metrics are sent. |

The defaults, and what each setting does, are in [`docs/reference.md`](docs/reference.md).

## Database migrations

The schema is a list of SQL files, `BookASpace.WebApi/Data/Migrations/V001__initial_schema.sql` and the ones after it.
[DbUp](https://dbup.readthedocs.io) applies each once, in the order of its name. The migrator does it, and the API never
does. At startup the API checks that the database has every file, so a version deployed before its schema never takes traffic.

```powershell
$env:ConnectionStrings__db = "Server=<host>;Port=4000;User ID=<user>;Password=<password>;Database=bookaspace;SslMode=VerifyFull";
dotnet run --project ./BookASpace.DbMigrator -- apply;                     # apply the files that are new
dotnet run --project ./BookASpace.DbMigrator -- apply --create-database;   # the same, on a fresh server
```

To change the schema, add a file with the next number (`V002__what_it_does.sql`). Do not edit one that was released.
Tables and columns are plural and snake case, times are `datetime(6)` in UTC, enums are stored by name, and every relation
is a foreign key. The database sets `updated_at` on every update, so the server's time zone must be UTC. The API checks
this at startup.

## Moving data from the old schema

Older versions kept the same data in tables named like the entities (`UserAccount`, `TenantMember`, `Unit`), with numbers for
enums. `BookASpace.Importer` copies such a database into the new schema with the same IDs, and only ever reads the old one.
See [`BookASpace.Importer/README.md`](BookASpace.Importer/README.md). To switch over:

1. Make the new database and apply the schema: `dotnet BookASpace.DbMigrator.dll apply --create-database`.
2. Run `dotnet BookASpace.Importer.dll --dry-run`, with `Import__Source` set to the old database (a login that can only read
   it). Read the report.
3. Run it again without `--dry-run`. It can run any number of times: unchanged rows are skipped.
4. Stop the old API, and run the importer once more to bring over what changed.
5. Start the new API on the new database, and check `GET /health`. Keep the old database until you are sure.

## Tests

The API tests use [TUnit](https://tunit.dev) and run the API in memory, with Google Calendar and Telegram faked, so they
need no secrets. They run against TiDB, as production does, because it reads inside transactions differently to MySQL. The
AppHost starts it in a container, so all you need is Docker. Every run creates and drops a database of its own.

```powershell
dotnet test;
```

The web app's tests are in [`web/README.md`](web/README.md).

## Deploying

The API is the root `Dockerfile` (`docker build -t bookaspace .`), and `compose.yaml` builds the same image. The image also
has the migrator and the importer, so a hook can apply the schema before the new version starts:
`dotnet BookASpace.DbMigrator.dll apply`.

* Point the host's health check at `GET /health` on port 8080. It says `Healthy` only if the database answers.
* Mount a persistent volume at `/app/keys`, or every redeploy logs everyone out.
* Set the settings above, and run behind a proxy that sets `X-Forwarded-For` and `X-Forwarded-Proto`.
* Set `OTEL_EXPORTER_OTLP_ENDPOINT` to send metrics. They are listed in [`docs/reference.md`](docs/reference.md#metrics).

The web app is deployed on Cloudflare Pages, project `bookaspace`, with the root directory `web`.
