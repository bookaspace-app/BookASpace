# BookASpace

BookASpace is a facility booking system. People in an organization book the rooms, courts and other facilities that the organization shares. This repository has five parts:

* `api/`: the API, written in Kotlin with Ktor and Exposed.
* `migrator/`: a command line tool that makes the database schema, and runs the commands that operators need.
* `importer/`: a command line tool, `bookaspace-import`, that copies a database of the .NET version into a new one (see [Moving from the .NET version](#moving-from-the-net-version)).
* `web/`: the web app, written with Nuxt, which people see as "Book A Space".
* `docs/`: the decision record and the runbooks.

## Get started

You need:

* Node.js and pnpm
* Docker, for the database
* DevTunnel
* Telegram Bot Token

The API, the migrator and the importer are built with [Kotlin Toolchain](https://kotlin-toolchain.org), a build tool from JetBrains.
It comes with the repository as `./kotlin` (on Windows, `kotlin.bat`). The first run downloads the tool. If the machine has no JDK 21,
it downloads one too. `project.yaml` lists the modules, each module has a `module.yaml`, and `libs.versions.toml` has the versions of
the libraries.

| Task | Command |
| --- | --- |
| Build everything | `./kotlin build` |
| Run all tests | `./kotlin test` |
| Run the tests of one module | `./kotlin test -m importer` |
| Run one test class | `./kotlin test -m api --include-classes='app.bookaspace.data.SchemaTests'` |
| Run one test | `./kotlin test -m api --include-test='app.bookaspace.data.SchemaTests.Running the migrations again changes nothing'` |
| Run a program | `./kotlin run -m api`, `./kotlin run -m migrator -- <arguments>` |
| Make executable jars | `./kotlin package --format=executable-jar -m api -m migrator -m importer` |

`./kotlin package` writes each jar to `build/tasks/_<module>_executableJarJvm/<module>-jvm-executable.jar`. Run one with `java -jar <jar>`.

Create a tunnel:

```powershell
devtunnel create bookaspace -a -d "BookASpace";
devtunnel port create bookaspace -p 5204 --protocol http;
devtunnel host bookaspace;
```

The API only serves HTTP, on port 5204 (what Telegram calls goes through the tunnel, which does the HTTPS).

Visit the URL provided and grant access.

In future runs, you only need to start the tunnel:

```powershell
devtunnel host bookaspace;
```

Take note of the URL provided and set it as environment variables as show below. They go in a file called `.env` at the root of the repository,
which git ignores: copy [`.env.example`](.env.example), which lists everything that can be set, and fill in what you have. `docker compose` passes
the file to the API and to the web app. `./kotlin run` does not read the file, so you load it into your shell (see below).

```bash
cp .env.example .env
```

```
TELEGRAM_TOKEN=<YOUR_TOKEN_HERE>
TELEGRAM_WEBHOOK_URL=<YOUR_DEVTUNNEL_HERE>/bot
TELEGRAM_WEBHOOK_SECRET=<A_RANDOM_STRING>
```

Every setting is an environment variable. [`api/resources/application.yaml`](api/resources/application.yaml) lists them all, and this README says what each
is for.

`TELEGRAM_WEBHOOK_SECRET` is registered with Telegram and checked on every update to `/bot`, so that only
Telegram can talk to the bot. Use 16 to 256 characters of `A-Z`, `a-z`, `0-9`, `_` or `-`, for example the
output of `openssl rand -hex 32`. The API will not start without it.

Bookings are copied to an organization's Google Calendar, once it connects one, as a service account. Set its JSON key, in
base64, with `GOOGLE_SERVICE_ACCOUNT_JSON_BASE64=<THE_KEY_IN_BASE64>` in `.env` (see
[Google Calendar](#google-calendar)). The API will not start without it, or without the Telegram settings above.

Start everything, which is the database (TiDB), the migrator that applies its schema, the API (on http://localhost:5204) and the web app
(on http://localhost:3000):

```bash
docker compose up --build
```

Or run the API and the web app yourself, and only the database in a container. The schema has to be applied before the API will start (see
[Database](#database)):

```bash
docker compose up -d tidb
set -a; . ./.env; set +a    # load .env into this shell
export PORT=5204 DATABASE_URL=jdbc:mysql://127.0.0.1:4000/bookaspace DATABASE_USER=root
export CORS_ORIGINS=http://localhost:3000 COOKIE_SECURE=false
./kotlin run -m migrator -- apply --create-database
./kotlin run -m api         # keeps running, so start the web app in a second terminal
pnpm install
pnpm --filter bookaspace-web dev
```

With these values, the API runs on http://localhost:5204 against the TiDB at `127.0.0.1:4000`, as with `docker compose`, and lets the web app at
http://localhost:3000 in. For another port or database, change `PORT`, `DATABASE_URL`, `DATABASE_USER` or `DATABASE_PASSWORD`. The migrator
takes the same database variables. In PowerShell, set each variable with `$env:NAME = "..."` and use `.\kotlin.bat`.

The web app is built to sign people in with a phone number and a code on Telegram (what is deployed until the switch to accounts), or with Clerk, which
gives it the pages for accounts and organizations, `/t/{slug}`, for bookings, the timeline, and the admins of an organization. Which is decided when it
is built: see [`web/README.md`](web/README.md), which also says how its pages are checked in a browser.

## Database

Everything is kept in a database on [TiDB](https://www.pingcap.com/tidb/). The API reaches it with [Exposed](https://github.com/JetBrains/Exposed) over JDBC (see `docs/adr/`
for why TiDB). The table objects in the code, under `api/src/app/bookaspace/`, describe the schema. The SQL files in
`api/resources/db/migration` make it on a database, with [Flyway](https://documentation.red-gate.com/flyway). `V1__initial_schema.sql` is the first. A test makes sure that
the migrations produce exactly what the table objects describe.

The tables have plural snake_case names. Foreign keys are declared, and each one says what happens on delete. Ids are UUIDs (`BINARY(16)`), times are UTC (`DATETIME(6)`), and
enums are stored by name (`Active`, `Pending`, `Unclaimed`), not by number.

| Table | What it holds |
| --- | --- |
| `accounts` | People who signed in with Clerk (`clerk_user_id`, `name`, `email`) |
| `tenants` | Organizations: `slug`, time zone, `slot_minutes`, `status`, `requires_approval`, `is_claiming_enabled` |
| `teams`, `members`, `invites` | What an organization is made of, and how people join it |
| `calendar_connections`, `booking_calendar_events` | The Google Calendar of an organization, and which version of each booking was sent to it |
| `facilities`, `facility_teams` | What people book, and which teams can book it |
| `bookings` | One row for each booking: `starts_at`, `ends_at`, `title`, `contact_name`, `contact_phone`, `revision`, `cancelled_at` |
| `member_claim_tokens` | One-time tokens for claiming a place from before accounts |
| `telegram_links`, `telegram_link_tokens` | The Telegram chat of an account, and the one-time token that makes one |
| `outbox_messages` | Work that follows a change (see [Outbox](#outbox)), with a JSON `payload` |
| `audit_entries` | What was done to an organization (see [What admins have done](#what-admins-have-done)) |
| `login_codes`, `roster_entries` | The phone number sign-in: Telegram codes, and the roster of people with their phone numbers |

The schema is applied with the migrator, which the API never does itself:

```bash
export DATABASE_URL="jdbc:mysql://<host>:4000/bookaspace?sslMode=VERIFY_IDENTITY"
export DATABASE_USER=<user>
export DATABASE_PASSWORD=<password>
./kotlin run -m migrator -- apply                       # run the migrations that have not been run
./kotlin run -m migrator -- apply --create-database     # the same, on a fresh server: it makes the database first
./kotlin run -m migrator -- diff                        # what the table objects have that the database lacks
```

(In PowerShell, `$env:DATABASE_URL = "..."` and `.\kotlin.bat`.) `diff` needs the database to be there already.

`diff` prints the SQL statements that would make the database match the table objects. It changes nothing. It exits 2 if there are any, and
`./kotlin run` passes that exit code on.

`migrator --help` lists the other commands, and `migrator <command> --help` their options.

To change the schema, change the table objects. Run `migrator diff` against a database that has the migrations so far. Copy the statements it prints into the next file,
`api/resources/db/migration/V<n>__<what>.sql`, and read them before you commit. A migration is SQL that a person has read, so there is no option that drops
columns by itself.

The API needs `DATABASE_URL`, which is a JDBC URL that names the database, and refuses to start without it (`DATABASE_USER` and `DATABASE_PASSWORD` are its login, and
`DATABASE_MAX_POOL_SIZE` is how many connections it keeps, 20 if not set). At startup it checks that no migration is waiting or has failed, and that the schema is what the
table objects describe. It refuses to start if not, so a version deployed before its schema was applied never takes traffic. Turn the check off with
`VALIDATE_DATABASE_SCHEMA=false`.

What is booked with the phone number sign-in, and its users, facilities, roster and login codes, belong to the organization named by `PHONE_TENANT_SLUG`, which has to exist.
The setting has no default: the phone number sign-in needs it. For local runs, use the slug `demo`.

A facility is never booked twice, including by requests at the same moment: booking, or moving a booking onto a
facility, first locks the facility's row, then looks for a clash with a locking read. Cancelling keeps the booking,
marked as cancelled. Whoever made a booking never changes. Changing one records who did. The contact is stored with the booking.

### Signing in with Clerk

With `Clerk:Issuer` (Clerk's Frontend API, such as `https://example.clerk.accounts.dev`) set, the
API also accepts Clerk session tokens as `Authorization: Bearer` tokens, alongside the Telegram code and cookie the app uses
today. `Clerk:AuthorizedParties` lists the origins of the apps that may use one, checked against the token's `azp` (it is
required), so a token issued to another app on the same Clerk instance is refused. The keys come from
`{Issuer}/.well-known/jwks.json` and are kept for 24 hours and fetched at most 10 times a minute (`Clerk:JwksUrl` if they are elsewhere). Only RS256 is accepted, and a
token has to be signed, unexpired, from that issuer, and for someone.

Whoever signs in gets an account (a row in `accounts`), made the first time they are seen from their token's `sub`, `email` and `name`
(add `email` and `name` as custom claims in Clerk's session token settings), kept up to date from it, and belonging to no
organization until they are a member of one. `GET /me` says who is signed in and which organizations they belong to. Enums are
written in words in JSON.

### Using it from an AI assistant (MCP)

With `MCP_RESOURCE_URL` set to the API's public address and `/mcp`, such as `https://api.example.com/mcp`, people can use BookASpace from an assistant that speaks the
[Model Context Protocol](https://modelcontextprotocol.io), such as Claude, ChatGPT or an editor. They add that address to it, sign in with Clerk in the browser, and agree to it
acting for them. It is off if the setting is empty. It needs `CLERK_ISSUER`, so it is for people with accounts, and not for the phone number and Telegram code sign-in.

| Tool | What it does |
| --- | --- |
| `list_organizations` | The organizations they are in, with the time zone and slot length of each |
| `list_facilities` | What they can book in one |
| `list_bookings`, `get_booking` | What is booked, by anyone: the next 31 days, or a window of up to 93, and 200 at most |
| `create_bookings` | Books one or more slots as them: all, or none |
| `update_booking`, `cancel_booking` | Changes or cancels a booking of theirs or their team's (or anyone's, for an admin). What is left out of a change stays as it was |

The tools and the API's routes run the same code, so an assistant is held to the same rules, limits and record of changes as the person. Running an organization (members, teams,
facilities, settings, deleting it) is only in the web app.

To turn it on:

1. In the Clerk Dashboard, under **Agents**, **MCP servers**, add the address, exactly as `MCP_RESOURCE_URL` has it (or run `clerk agents mcp configure <address>`). This makes Clerk put the address in the
   tokens (`aud`), which the API insists on, and lets assistants introduce themselves with a client ID metadata document. For older ones that can't, also turn on dynamic client registration.
2. Set `MCP_RESOURCE_URL` on the API, and restart it. Its host has to be the one requests arrive with, so a proxy in front has to leave `Host` as it was.
3. The web app tells people how to connect an assistant, on the home page and in the guide of each organization. It gives them the API's address and `/mcp`. If yours is another, build the web app
   with it in `NUXT_PUBLIC_MCP_URL`. If you leave MCP off, build it with `NUXT_PUBLIC_MCP_URL` empty, and it says nothing of assistants.
4. Check it with `clerk agents mcp check <address>`, or see that `GET /.well-known/oauth-protected-resource/mcp` names Clerk.

An assistant that runs in a web page (and not on its maker's servers) also needs its origin in `CORS_ORIGINS`.

The tokens are Clerk's OAuth access tokens, and are good for `/mcp` only: the rest of the API refuses them, and `/mcp` refuses the web app's session tokens. They are checked without asking
Clerk, so **an assistant that somebody disconnects in Clerk can go on until its token runs out, which is up to a day**. Somebody removed from an organization, or whose account is deleted, is
refused at once, as that is looked up for every request.

### Organizations

Anyone signed in with Clerk can make an organization with `POST /tenants` (`name`, `slug`, and optionally `timeZone`, an IANA
name that is UTC if left out, and `defaultCountryCode`), and becomes its admin. The slug is its address, `/t/{slug}`: lower case
letters, digits and hyphens, 3 to 63 of them, starting and ending with a letter or digit. Some words, such as `api` and `admin`,
are kept back. Nobody can make more than `Limits:MaxTenantsPerUser` (3) themselves, and a slug that is taken is a 409.

Everything that belongs to an organization is under `/t/{slug}`, and the organization is found from the address, never from what
is sent. Only an active member gets in. Someone who is not a member, or has left, is told there is no such organization, the same as
for an address that is not one, so addresses cannot be tried to find which exist. Someone waiting to be let in gets a 403 saying so,
and so does anyone in an organization that has been suspended. `GET /t/{slug}` says what the organization is and who the caller is
in it, and `PUT /t/{slug}/me` changes what they are called in it (`displayName`). `GET` and `PUT /t/{slug}/settings` are for
admins: name, time zone, calling code, the length of a slot (15, 30 or 60 minutes) and whether people who join with an invite wait
to be approved (they do unless it is turned off).

What somebody is called in an organization, which is what everyone in it sees, is the organization's own. It starts as the name
on their account (its email if it has none) when they make or join it, unless they give another when they join, and they or an
admin can change it. While it is still the name on their account it follows that name: one changed with Clerk is changed in
every organization where they are called by the old one, apart from those they have left, and each of those writes down that
they did (`member.renamed`). A name made different, such as a rank in front, stays as it is.

Admins manage what the organization is made of, all under `/t/{slug}`:

- Teams: `GET /teams` (every member, as it is what people pick from), and `POST /teams`, `PUT /teams/{id}`, `DELETE /teams/{id}`
  for admins. A team cannot be deleted while people are in it or bookings were made for it. One that goes takes the access it
  gave to facilities with it.
- Facilities: `GET /facilities`, `POST /facilities`, `PUT /facilities/{id}` (which replaces who can book it), `DELETE
  /facilities/{id}`. A facility is available to everyone, or to the teams listed, which have to be the organization's own. One
  that anything was booked on (cancelled or not) cannot be deleted.
- Members: `GET /members` (`?includeRemoved=true` for those who have left), `POST /members` and `PUT /members/{id}`.
  Adding someone is by phone number, and they are unclaimed until they sign in. A phone number with a plus (or 00) is taken
  as it is, and one without is in the organization's country. `PUT` sets their name, phone, team, role (`Member` or `Admin`),
  whose bookings they hear about (`None`, `Team`, `All`), and `membership`: `In` lets them in (or lets someone waiting in),
  `Removed` takes them out. The organization always keeps an admin: the change that would take the last one is a 409.

Members book under `/t/{slug}` too:

- `GET /facilities/bookable` is what the caller can book: what is available to everyone, and what their team has been given
  (admins can book anything).
- `POST /bookings` books one or more `slots` (`facilityId`, `startDateTime`, `endDateTime`, up to 50 of them) with the same
  `title`, `description` and contact (`contactName`, `contactPhone`, written on the booking as they are). All of them, or
  none if any clashes (a 409 that says which slot, and with what). Times have to be in the future and on the organization's
  slot length (15, 30 or 60 minutes) in its time zone, whichever offset they are sent in.
- `GET /bookings` lists bookings, earliest first, cancelled ones left out. With no `from` and no `to`, every one of
  them. With a window (`from` and `to`; if only one is given the other is 31 days away, and at most 93 days), those that
  share any time with it. Also `facilityId`, `bookedBy`, and `mine=true`. `GET /bookings/{id}` reads one.
- `PUT /bookings/{id}` changes what it says and, if both are given, its time. `DELETE /bookings/{id}` cancels it, and the
  booking is kept. Their booker, anyone in the booker's team, and admins can. A booking that is over cannot be moved, and one
  that has started can only have its end changed. Whoever made a booking never changes.

A facility is never booked twice at once, whichever way it is booked: booking, and moving a booking, lock the facility's row
and then look for a clash with a locking read (see Database). When a lot of requests are after the same facility, TiDB can turn
one away ("pessimistic lock retry limit reached", or a deadlock), so a booking that was turned away is run again, up to five times.

People join with a link an admin shares in a chat, as there is no email:

- `POST /t/{slug}/invites` makes one (`role`, `teamId`, `expiresInDays` from 1 to 30, `maxUses` from 1 to 100), and returns its
  `token` **once**: only a SHA-256 of it is kept, so it cannot be shown again. `GET /t/{slug}/invites` lists the latest 100 and
  whether each is still `Active`, `Expired`, `Revoked` or `UsedUp`, and `DELETE /t/{slug}/invites/{id}` stops one. An
  organization can have `Limits:MaxActiveInvites` (20) going at once.
- Whoever has the token signs in and `GET /invites/{token}` says where it leads. A link that does not work, for any reason, is a
  404, so the reasons cannot be told apart. `POST /invites/{token}/Accept` joins (`displayName` if they want another than
  their name with Clerk). With `requireApproval` (the default) they are `Pending` and get a 403 from `/t/{slug}` until an admin lets
  them in (`PUT /t/{slug}/members/{id}` with `membership: In`). Otherwise they are `Active` at once. A use is taken in the
  statement that checks there is one left, so a link lets in no more than `maxUses` however many join together. Joining again
  changes nothing, and somebody an admin removed cannot come back with a link, only be let back in by an admin.

Telegram is where a person is told about bookings, connected to their account from the app:

- `POST /me/telegram/link` makes a link to open in Telegram (`https://t.me/<bot>?start=<token>`), which works once, for ten
  minutes. A new one replaces it, and the chat that is connected stays until the new one is opened. Opening it starts the bot, which is
  told whose account it is by the token, and the chat is then theirs. `GET /me/telegram` says whether one is connected, and
  `DELETE /me/telegram` disconnects it. The bot only takes a token in a private chat. A chat belongs to one account: connecting it
  to another takes it from the first. `Telegram:BotUsername` names the bot in the link, and is asked of Telegram if it is not set.
- A member is told in the chat their account connected, and otherwise in the one their phone number was linked to before, so
  people carried over from before are told as they were. Somebody waiting to be let in, or who has left, is told nothing.
  Somebody who is in more than one organization is told which one a booking is in.

**Claiming** moves people from the old sign-in (phone number and a Telegram code) to Clerk accounts. The import from the
previous version made them `Unclaimed` members with no account, and kept the Telegram chat the old version sent their codes
to (`legacy_telegram_chat_id` in `members`). A signed-in user claims their member row like this:

1. `GET /claims/{slug}` checks they can (404 if claiming is off, or they are a member already).
2. `POST /claims/{slug}/start` returns `https://t.me/<bot>?start=claim_<token>`, valid once for ten minutes.
3. They open it in Telegram. The bot gives their account the unclaimed member whose `legacy_telegram_chat_id` is the chat it came from,
   and connects that chat for notifications.

The member keeps its phone, team and notification scope, but its role is always **member**, even for old admins: the old bot
let anyone link their chat to another person's number, so the chat is not trusted with admin rights. Make the admins with
`java -jar /app/migrator.jar promote-admin --tenant acme --phone +6591234567` once they have claimed.
Claiming is on (`is_claiming_enabled` in `tenants`, `claimingEnabled` in the settings) for an organization whose old row had it on, and an admin can turn it off but not back on. See
[Cutover 2](docs/runbooks/cutover-2-accounts.md).

When somebody deletes their Clerk account, Clerk tells `POST /webhooks/clerk` (subscribe it to `user.deleted`, and set the
endpoint's signing secret as `Clerk:WebhookSecret`, the `whsec_...` value). Webhooks are signed with Svix: one without a valid signature
over its ID, time and body, or older than five minutes, is a 401, and none are accepted without the secret (503). The account is
erased: its name and email are cleared, its places are made former members (no name, phone or chat, not an admin, not told
anything), and its Telegram link is removed. Bookings stay, with who made them shown as "Former member". The contact
typed on a booking is part of the booking and stays. Being told twice, or about someone who never signed in, changes nothing. If it
was the only admin of an organization, the API logs a warning, and `promote-admin` makes another.

### What admins have done

`GET /t/{slug}/audit` (admins only) says what has been done to an organization, the latest first: its settings changed, teams and facilities added, changed
and deleted, invite links made and stopped, people added by phone number, joining with a link, being let in or turned away, changed (name, phone number, team,
role, whose bookings they are told about), removed and let back in, or taking over their places from before accounts, and it being made, and suspended or made
available again by whoever runs the system. Each says who did it, what was done in words, and what it was done to. `limit` (50, at most 200) and `before` (the `at` of the last one seen) page back through it. Nothing is written for
a change that was refused or that changed nothing.

An entry has no name of a person in it: who did it, and who it was done to, are kept as who they are in the organization, and turned into names when it is
read, so that when somebody's account is erased they are a former member here too, and what they did stays.

### Deleting an organization

An admin of an organization can delete it, in two steps so that a mistake can be undone. `POST /tenants/{slug}/deletion` with `{ "confirm": "<the slug>" }`
(typing its address, to say they mean it) makes it **pending deletion**: nobody in it can use it (a 403 with the code `pending-deletion`, and its invite
links look as if they were never there), nothing is deleted, and `GET /me` tells the people in it, in `tenantStatus` and `deleteAfter`, that it is to be deleted and
when. Any admin of it can take it back with `DELETE /tenants/{slug}/deletion` until it has been deleted for good, even after the time is up, and it is as it was.
`TENANT_DELETION_GRACE_DAYS` (30) is how long from asking until it can be deleted for good. Only an organization that is active can be asked to be deleted (not one that
is suspended, or that is to be already), and one that is to be deleted cannot be suspended: `suspend` says so and exits with 1. Both are written in its history.

Nothing is deleted for good until `purge-tenants` is run, which deletes the organizations that are due, and everything of them (accounts stay), by
their ID, in a transaction for each. Run it on a schedule. `--dry-run` says what it would delete, `--tenant <slug>` is for one, and `--early` with it deletes one
that an admin has asked to be deleted before the time is up, for when somebody has to be erased sooner. See [the runbook](docs/runbooks/offboarding.md).

### Getting a copy of the data

Anybody signed in can download what is kept about them, `GET /me/export`, as a JSON file: their account (name, email), the Telegram chat they connected, every
organization they are, or were, or asked to be in (with the name, phone number and team they have there), and every booking they made, cancelled ones and
the contact written on each included. What they changed or cancelled of somebody else's booking is only said to have been, and when: what it was for
is not theirs. Nothing about anybody else is in it.

An admin can download everything of their organization, `GET /t/{slug}/export`: its settings, teams, facilities, everybody in it (removed ones and phone numbers
included), every booking (cancelled ones, and who to contact, included), the invite links that were made (never the links, only a hash of each is kept),
and its history. As it has everybody's phone number, taking a copy is written in its history. Both are limited (`export`, above), and neither deletes anything:
deleting is [offboarding](docs/runbooks/offboarding.md).

### Running the system: looking at and suspending organizations

Anybody can make an organization, so whoever runs the system can stop one being used. From the migrator, which is in the image:

```bash
java -jar /app/migrator.jar list-tenants            # slug, name, status, how many people, how many bookings in the last day
java -jar /app/migrator.jar suspend --tenant some-org
java -jar /app/migrator.jar unsuspend --tenant some-org
```

Nobody in a suspended organization can use it, its admins included: everything under `/t/{slug}` is a 403 with the code `unavailable` (the web app says it
has been paused, and to ask its admins), and it looks as if its invite links were never there, so nobody can join. Nothing is deleted, and `unsuspend`
puts it back as it was. Doing either twice changes nothing. Both exit with 1 if there is no such organization.

**Nothing is sent for it either**, and the same goes for an organization that is to be deleted. The outbox does not take messages of an organization that is not
active: Telegram notifications about it are skipped (marked `Skipped`, and not sent later if it is made active again, as they are about what happened then), and
calendar messages wait, untried, and go when it is active again, so its calendar catches up. Nothing is added to its calendar by the daily check either. A message
that the dispatcher had taken at the moment it was suspended is still stopped before Telegram is asked. (Replies to somebody who asks the bot something, such as
connecting Telegram, are not about an organization, and are still answered.)

### Outbox

Work that follows a change, such as telling people about it, is written to the `outbox_messages` table in the same
transaction as the change, so it is neither lost when the change is kept nor left behind when it is not. A background
dispatcher (`OutboxDispatcher`) takes the messages that are due, has the handler for their type do them, and puts back the
ones that fail, 5 seconds later the first time and twice as long each time up to 15 minutes, until they have been tried
`Outbox:MaxAttempts` times (8), when they are kept as `Dead`, with the error (`last_error`), rather than tried again. Handlers have to be
safe to repeat.

TiDB has no `SKIP LOCKED`, so messages are taken with a lease, in a single statement: any number of API instances can run
at once, as they do while a new version starts, and a message that an instance died holding is taken over when its lease
(`Outbox:LeaseDuration`, 2 minutes) runs out. Only whoever holds the lease can say the message is done or failed. Messages
that are done are removed after `Outbox:Retention` (7 days). `Outbox:PollInterval` (10 seconds) is how long an idle
dispatcher waits before looking, for messages written by another instance, and `Outbox:TenantId` limits it to one tenant.

Telling people about bookings on Telegram goes through the outbox: whoever made the booking,
plus those who asked to hear about everyone's bookings or their team's, once each. Bookings made together are one message
that lists them, not one for each. People with no Telegram are left out, and so are those who have blocked the bot. A
Telegram outage is tried again later without telling twice the people who were told already. Times are in the tenant's
time zone. Sending is kept to `Telegram:MessagesPerSecond` (25) across everything, as Telegram allows a bot about 30.

### Google Calendar

A tenant can have a Google Calendar its bookings are copied to, one way: what is in the calendar is never read back. The
`calendar_connections` table says which (`calendar_id`, which the service account in `Google:ServiceAccountJsonCredential`
must have been given access to). While its `status` is `Active`, every booking made, changed or cancelled writes an
outbox message, and `CalendarBookingSync` sends the booking as it is when the message is handled, so retries and messages
handled out of order cannot send old news. The event's ID is the booking's ID without dashes, as it was when bookings
were kept in the calendar, so events already there are updated rather than added again, and cancelling removes them.

Google refusing the calendar (401, 404, or 403 for anything but the rate limit) marks the connection `Failed`, with the
error in `last_error`, and stops sending to it until someone puts it right and sets it `Active` again. Anything else, such
as a rate limit or a problem at Google, is tried again like any outbox message. `booking_calendar_events` records which
version of each booking was sent. `CalendarReconciler` finds bookings that are not in the calendar as they are now, and
sends them, every `CalendarSync:Interval` (24 hours), which is also how a calendar connected after bookings were made gets
them. Bookings that ended over a week ago are left alone.

### Metrics

The API sends metrics with OpenTelemetry to wherever `OTEL_EXPORTER_OTLP_ENDPOINT` points (with `OTEL_EXPORTER_OTLP_HEADERS` and
`OTEL_SERVICE_NAME` as usual, for a hosted collector). Locally, nothing is sent until you point it at a collector of your own. There are those for requests (rate, duration,
how many failed), database statements, the calls to Telegram and Google, the JVM (memory, garbage collection, threads, CPU), and the ones of this system, in the meter `BookASpace`, which are the ones below.
The first four have the names of OpenTelemetry's [semantic conventions](https://opentelemetry.io/docs/specs/semconv/), and there are spans for requests, statements and calls too. Do not add the OpenTelemetry Java agent as well,
or they are counted twice. In Prometheus
a name has its dots as underscores, a unit on the end and `_total` on counters: `bookaspace.outbox.messages` is `bookaspace_outbox_messages_total`, and `bookaspace.db.transaction.duration`
is `bookaspace_db_transaction_duration_seconds`.

None is for one organization, so the number of lines does not grow as they do, and the tags are ours (a type of message, an outcome), never what somebody typed. To find out
which organization it is, look in the audit log, at the `outbox_messages` table, or at `list-tenants`.

| Metric | Tags | What it says |
| --- | --- | --- |
| `bookaspace.outbox.pending` (gauge) | `type` | Messages due and not handled yet |
| `bookaspace.outbox.oldest_due.age` (gauge, seconds) | `type` | How long ago the oldest of them should have been handled. Growing means what is sent is not getting there |
| `bookaspace.outbox.dead` (gauge) | `type` | Messages given up on and kept to see what failed (`last_error`). Anything but 0 needs looking at |
| `bookaspace.outbox.held` (gauge) | | Messages waiting because their organization is suspended, or is to be deleted |
| `bookaspace.outbox.messages` | `type`, `outcome` | What became of each message: `done`, `retry`, `dead` (`type` is `unknown` for one given up on because its dispatcher kept stopping) or `skipped` |
| `bookaspace.outbox.handle.duration` (seconds) | `type` | How long a message took to handle, whether or not it worked |
| `bookaspace.telegram.messages` | `result` | One for each person: `sent`, `blocked` (they stopped the bot, which is normal) or `failed` (tried again later) |
| `bookaspace.telegram.send.duration` (seconds) | | How long Telegram took to take a message, not counting waiting to keep to its limit |
| `bookaspace.calendar.connections.failed` | | Calendars Google refused, which stopped being sent to |
| `bookaspace.calendar.connections` (gauge) | `status` | Calendars by status: `Active`, `Failed`, `Disabled` or `Pending` |
| `bookaspace.db.transaction.duration` (seconds) | `outcome` | How long a transaction took, from taking a connection to the commit or the rollback: `committed` or `failed` |
| `bookaspace.db.transaction.retries` | `reason` | A transaction run again because the database turned it away: `lock_retry_limit`, `deadlock`, `lock_wait_timeout` or `write_conflict` |
| `bookaspace.db.transaction.given_up` | `reason` | The same, still turned away after the last go, which is somebody who got an error |
| `bookaspace.bookings.made`, `.changed`, `.cancelled` | | Bookings, one for each slot |
| `bookaspace.bookings.clashes` | | Requests to book or move refused because somebody else has the time |
| `bookaspace.quota.refusals` | `limit` | An organization at a limit: `team-limit`, `facility-limit`, `member-limit` or `booking-limit` |
| `bookaspace.auth.failures` | `reason` | Session tokens that were sent and refused: `azp` (not issued to one of `CLERK_AUTHORIZED_PARTIES`), `subject` or `invalid` (expired, wrongly signed, from an unknown key or issuer, or not a token), `access_token` (one meant for `/mcp`, sent to the rest of the API), and `mcp` (sent to `/mcp` and refused, for any reason). Having none is not a failure |
| `bookaspace.webhooks.received` | `type`, `result` | Clerk's webhooks: `accepted`, `invalid_signature` or `not_configured`. A type that is not one of Clerk's is `other`, and one that was not signed is `unknown` |
| `bookaspace.rate_limit.rejections` | `policy` | Requests refused for being too many, by which limit |
| `bookaspace.tenants` (gauge) | `status` | Organizations: `Active`, `Suspended`, `PendingDeletion` |
| `bookaspace.members` (gauge) | `status` | People in organizations, by status |
| `bookaspace.tenants.created`, `bookaspace.accounts.created`, `bookaspace.accounts.erased` | | Organizations made, people who signed in for the first time, and accounts erased after Clerk said they were deleted |
| `bookaspace.invites.used` | `outcome` | Joining with a link: `joined`, `waiting` (for an admin), `already_in`, `full`, `unusable` (ended, revoked or used up) or `not_found` |
| `bookaspace.claims.completed`, `bookaspace.telegram.linked` | | People who took over their place from before accounts, and Telegram chats connected to an account |

The spans of statements have the SQL without its values. An address that is called is cut to its host in every span, since Telegram's has the bot's token in it and Google's the calendar's ID.

#### New Relic

Set these, with a license key (not a user key), and `https://otlp.eu01.nr-data.net` for an account in the EU:

```bash
OTEL_EXPORTER_OTLP_ENDPOINT=https://otlp.nr-data.net
OTEL_EXPORTER_OTLP_HEADERS=api-key=<license key>
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
OTEL_EXPORTER_OTLP_COMPRESSION=gzip
OTEL_EXPORTER_OTLP_METRICS_TEMPORALITY_PREFERENCE=delta
OTEL_EXPORTER_OTLP_METRICS_DEFAULT_HISTOGRAM_AGGREGATION=base2_exponential_bucket_histogram
OTEL_ATTRIBUTE_VALUE_LENGTH_LIMIT=4095
OTEL_SEMCONV_STABILITY_OPT_IN=database
```

The Docker image sets `OTEL_SEMCONV_STABILITY_OPT_IN=database`. For the US and EU endpoints above, the SDK defaults to the listed protocol, compression, metric settings and attribute limit. Supply the endpoint and license header at runtime. Separate trace and metric endpoints also work, using their full signal paths.

Set `OTEL_LOGS_EXPORTER=otlp` to also send Logback events at INFO and above. Console output stays enabled.
Use `OTEL_EXPORTER_OTLP_LOGS_ENDPOINT` for a separate destination (include `/v1/logs` for HTTP).
Review messages and exceptions before enabling export. They can include phone numbers and request URLs. Span filtering does not redact logs.

##### Following a request

In **APM & Services → BookASpace → Distributed tracing**, select a time window after deployment. Send a request such as `GET /health` and look up the
`X-BookASpace-Trace-Id` response header as `trace.id`. The server span is the root unless the caller supplied a valid W3C `traceparent`, in which case
the API continues that trace and honors the upstream sampling decision by default. The name uses the method and matched route, such as
`GET /booking/{id}`. Raw request paths and query strings are omitted from exported span attributes. Metric exemplars are disabled to protect URLs.

At startup the API sets `io.ktor.internal.disable.sfg=true` before the first Ktor client or server request. This works around a
[coroutine context leak](https://github.com/open-telemetry/opentelemetry-java-instrumentation/issues/16430) on persistent connections.
When upgrading Ktor, run the sequential request test in `TelemetryExportTests` before removing this JVM-wide setting.

To see which HTTP routes have sent spans recently, run this NRQL query with the configured service name.

```sql
FROM Span SELECT count(*)
WHERE service.name = 'BookASpace' AND http.route IS NOT NULL
FACET name SINCE 30 minutes ago
```

In the timeline, expand the request to see body handling, database transactions and calls to other services.

- Each outer database attempt has one `db.transaction` span. Its children show Hikari pool checkout, setting autocommit, SQL, `COMMIT` or `ROLLBACK`,
  and connection release. Filter on `bookaspace.db.transaction.outcome` for `committed` or `failed`. Retry waits appear as `db.retry.backoff` or `http.retry.backoff`.
- For bookings, follow `outbox.enqueue` to `outbox.handle` for Telegram and Calendar work. Delivery can finish after the response, so use the server span
  for HTTP latency. Each new message carries only the W3C trace parent in an optional JSON field. Older messages without it start their own delivery traces.
- Routine outbox checks and database gauge reads still emit metrics. Their traces are off by default, including failed polls, which the API logs.
  Set `BOOKASPACE_TRACE_POLLING=true` and restart to inspect `outbox.poll` and `database.gauges.refresh`. Startup checks and scheduled calendar reconciliation
  have separate traces. The time between polls is outside those spans.

New Relic calls time outside child spans **Uninstrumented time**. Some of it is ordinary application work, such as building SQL or mapping result rows.

The database setting gives statements the current names of the conventions, and the metric `db.client.operation.duration`. Without it they have the older names, in spans alone.
The service is `BookASpace`, under APM & Services. A page there that says the experience "depends matching data against a variety of standard semantic conventions" has found nothing of what it
shows for the time that is chosen: the summary needs requests, and Databases, External services and JVM need their own. If every page says so, nothing is arriving: look for
`Failed to export` in the API's log.

What is worth being told about:

- **`bookaspace.outbox.dead` above 0**, or **`bookaspace.outbox.oldest_due.age` over five minutes**, which is Telegram or Google being down, or the API not running its dispatcher. Sending is
  the part nobody sees fail.
- **`bookaspace.db.transaction.given_up` going up at all** is somebody who got an error, and **`bookaspace.db.transaction.retries` going up a lot** is the database being fought over.
  Along with transactions that are `failed` in **`bookaspace.db.transaction.duration`**, and its 99th percentile (over a second), this is TiDB not coping.
- **`bookaspace.calendar.connections{status="Failed"}` going up**: an organization's calendar was refused, and stays that way until somebody puts it right.
- **`bookaspace.telegram.messages{result="failed"}` as a share of what is sent**. `blocked` is people who left, and is not a problem.
- **`bookaspace.auth.failures{reason="azp"}`**: the web app is at an address `CLERK_AUTHORIZED_PARTIES` does not have. A lot of `invalid` is Clerk's keys not being fetched, or tokens that ran out, which is
  normal in small numbers, as people leave tabs open. **`bookaspace.webhooks.received{result="invalid_signature"}`** is the wrong `CLERK_WEBHOOK_SECRET`, or someone trying.
- **`bookaspace.rate_limit.rejections` and `bookaspace.quota.refusals`** suddenly high: somebody is trying to fill the system, or a limit is too low for what people do.
- For whether it is being used: the rate of **`bookaspace.bookings.made`**, **`bookaspace.tenants.created`** and **`bookaspace.accounts.created`**, and **`bookaspace.tenants{status="Suspended"}`**.

The gauges are read from the database every `DATABASE_GAUGES_INTERVAL` (`PT30S`, 30 seconds, and `PT0S` turns it off), not when they are scraped, so a scrape is not a
query, and they are the same for every instance, so with more than one, take the largest of them and not the sum. The counters are for one instance each, so add them up.
A gauge says nothing until the first look, and keeps the last one when the database cannot be reached, which is what the health check is for.

## Testing

The tests use JUnit 5 and run the API for real, on a server of its own on a random port, with Google Calendar and Telegram faked, so they
need no secrets. The database they use is [TiDB](https://www.pingcap.com/tidb/), as production's is, because it reads
inside transactions differently to MySQL. They start it in a container (with Testcontainers), so all they need is Docker,
and every run creates, and drops, a database of its own on it.

```bash
./kotlin test
```

That runs the tests of `api/`, `migrator/` and `importer/`. Run one module with `./kotlin test -m importer`. The test helpers that the
modules share are in `api-test-fixtures/`.

To use a TiDB that is running already, such as the one of `docker compose up -d tidb`, name its server (a JDBC URL without a database) in `BOOKASPACE_TEST_DB_URL`, and Docker
is not needed. `BOOKASPACE_TEST_DB_USER` is the user (`root` if not set) and `BOOKASPACE_TEST_DB_PASSWORD` the password, if it has one:

```bash
BOOKASPACE_TEST_DB_URL=jdbc:mysql://127.0.0.1:4000 ./kotlin test
```

JUnit does not run a `@Test` method that returns a value, and a Kotlin `fun x() = runBlocking { ... }` returns whatever its last expression is, so there is a test in
each module that fails, naming the method, if there is one.

## Deploying

The API answers `GET /health` with `Healthy` in every environment. Point the host's health check at it (port
8080). The image includes `curl` because hosts like Coolify run the health check inside the container, and Coolify
only replaces the old container once it passes.

`/health` also checks that the database answers, so a version that cannot reach it is not put in place of the one that is
running, and says nothing more than `Healthy` or `Unhealthy`. The image carries the migrator too, so a hook that
runs in the container can apply the schema before the version starts: `java -jar /app/migrator.jar apply`.

Nothing is sent anywhere until `OTEL_EXPORTER_OTLP_ENDPOINT` is set to a collector, such as Grafana Cloud's or one of your own, with `OTEL_EXPORTER_OTLP_HEADERS` for
whatever it needs to let it in. Then the metrics in [Metrics](#metrics) are sent, and are worth putting alerts on before the first organization other than the ones that came from the .NET version is let in.

Behind a proxy such as Coolify's, the client's address and scheme come in `X-Forwarded-For` and `X-Forwarded-Proto`. Set `TRUST_PROXY_HEADERS=true` to
believe them, and the API takes the last address in `X-Forwarded-For`, the one the proxy saw. Enable it only when the API is reachable solely through
your reverse proxy: otherwise anybody can say they are somebody else with a header, and escape the per-address rate limit. It is off by default, and the address of the connection is used.

Some things are limited, so that being reachable by anyone does not make them a way to fill the database or to guess: making an
organization (10 an hour, for each person), looking at and using links to join or to claim a place (30 in 10 minutes, for each person), making links for
connecting Telegram (20 in 10 minutes, for each person), downloading a copy of data (5 in 10 minutes, for each person) and Clerk's webhooks (120 a minute, for each address). More than that is a 429 with `Retry-After`.
Turn them all off with `RATE_LIMITS_ENABLED=false`. People at one address, such as a whole office
on one network, are not one person: what is for a person is counted for their account.

What an organization can have, and make in a day, is limited too, so that one cannot use up what all of them share: `LIMIT_TEAMS` (50),
`LIMIT_FACILITIES` (100), `LIMIT_MEMBERS` (500, counting those waiting to be let in and those added by phone number, and not those removed) and
`LIMIT_BOOKINGS_PER_DAY` (1000 made in the last 24 hours, counting those cancelled, and counting each slot of a batch). Going over is a 403 whose error code says
which (`team-limit`, `facility-limit`, `member-limit` or `booking-limit`), and a batch is made whole or not at all. Somebody who is refused joining with a link,
or letting somebody back in, does not use up the link. They are looked at just before something is made, so a number made at the same moment can go a little over.

`READ_ONLY=true` makes the API read only: everything can be read and anything that changes something answers 503,
for while the data is being moved.

Set `TELEGRAM_WEBHOOK_SECRET` (see above) in the environment before deploying. The API registers it with
Telegram on startup and rejects bot updates that do not carry it.

Login cookies are encrypted with a key kept in the directory `COOKIE_KEYS_PATH` names, as the file `bookaspace-cookie-key.txt`. The Docker image keeps it in `/app/keys`, so
mount a persistent volume at that path or every redeploy generates a new key and logs everyone out. The volume has to be writable by the user the image runs as (1654).

The image starts the API with `java -jar /app/api.jar`, which is its entrypoint. It also has `/app/migrator.jar` and `/app/importer.jar`. The API serves HTTP on port 8080 (`PORT`), and has
no HTTPS: that is for the proxy in front of it. It reads its settings from the environment alone. The Java heap is 75% of the container's memory (`JDK_JAVA_OPTIONS` adds options
to the JVM).

## Moving from the .NET version

The API was written in .NET (ASP.NET Core with FastEndpoints and SqlSugar). It is now written in Kotlin, in `api/`, with the migrator in `migrator/` and the importer in `importer/`.

The new API does not run on the database of the .NET version. The schema is new: plural snake_case table names, foreign keys, and enums stored by name. The importer, `bookaspace-import`, copies the old database into a new one. Every row keeps its ID, because IDs are in links, in Google Calendar event IDs, in outbox payloads and in Telegram deep links. See [`importer/README.md`](importer/README.md) for what the importer maps, how it reports, and what it does not carry over.

### The cutover, in order

You need the old database (still in use), a new empty database on a TiDB server, and the new image.

1. Create the new database and its schema. Set `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD` to the new database, and run `java -jar /app/migrator.jar apply --create-database`. The new database must not be the old one: the importer refuses to run when both URLs name the same database.
2. Make a login for the old database that can only read (`SELECT`), and use it for the importer. The importer sends only `SELECT` statements. On MySQL it also asks the server for a read-only transaction. TiDB cannot enforce a read-only transaction, so on TiDB the login is the only safeguard that the server enforces.
3. Do a dry run. It reads the old database, maps every row, and compares it with the new database. It writes nothing:

   ```bash
   export IMPORT_SOURCE_URL='jdbc:mysql://<old host>:4000/<old database>'
   export IMPORT_SOURCE_USER=<read-only user>
   export IMPORT_SOURCE_PASSWORD=<password>
   export DATABASE_URL='jdbc:mysql://<new host>:4000/bookaspace'
   export DATABASE_USER=<user>
   export DATABASE_PASSWORD=<password>
   java -jar /app/importer.jar --dry-run
   ```

   In a container of the image, run the command as shown. In the repository, run `./kotlin run -m importer -- --dry-run` with the same variables. To try it on your own machine, put the `IMPORT_SOURCE_*` variables in `.env` or the shell, and run `docker compose --profile import run --rm importer --dry-run`. That command starts the `tidb` and `migrator` services of `compose.yaml` and imports into the database there. The `importer` service is not started by `docker compose up`.
4. Read the report. It lists failed rows with the reason for each, and notes on what the importer decided. A failed row is not copied, and its children fail with it. Fix the old data, or decide that you accept the loss. The exit code is 0 when every row was imported, 2 when some rows failed, 1 when the run stopped, and 64 when the arguments are wrong.
5. Run the import without `--dry-run`: `java -jar /app/importer.jar`. Read the report again.
6. Stop the old API, so that nobody changes the old database and it sends no more Telegram messages or calendar updates. If you want people to keep reading meanwhile, first set `Maintenance__ReadOnly=true` on it and redeploy it. Then run the import again. It skips rows that are the same, updates rows that differ, and creates rows that are new. A message can go out twice if both systems run, because the importer copies the messages that the old system has not sent yet.
7. Switch the API and the web app to the new system. Deploy the new API with the new `DATABASE_*` variables and the settings in the next section. Deploy the web app from `web/`. Check `GET /health` and sign in.

Do not run the import again after people started to use the new system. The importer compares each row with the old one, so it can overwrite what they changed.

People who sign in with a phone number keep their member rows, bookings and Telegram chats. Their sessions do not carry over (see the next section).

### What an operator must change

Settings and files:

- **Database.** The default database name is `bookaspace`. It was `fbs`. The old database is not changed, so keep it as a backup until you are sure.
- **Settings.** Every setting has a new name, in the table below. The database is a JDBC URL now, and not an ADO.NET connection string. Durations are ISO 8601 (`PT30S`, `PT5M`, `P1D`), and not `00:00:30`. The `OTEL_*` variables are as they were.
- **Sessions.** The session cookie is now `bookaspace_session`. The cookies that the .NET version gave people were encrypted with ASP.NET Data Protection, and the new API cannot read them. Everybody who signs in with a phone number and a Telegram code signs in once more. Clerk sessions are not affected. The new key is the file `bookaspace-cookie-key.txt` in `COOKIE_KEYS_PATH` (`/app/keys` in the image). The API does not read what the .NET version left there. Keep the volume, or everybody signs in again at every deploy.
- **Container.** The entrypoint is `java -jar /app/api.jar`, and not `dotnet Fbs.WebApi.dll`. The migrator is `java -jar /app/migrator.jar`, and not `dotnet Fbs.DbMigrator.dll`. The importer is `java -jar /app/importer.jar`. Change every deploy hook or scheduled task that runs them. The image is named `bookaspace`, still runs as user 1654, and listens on port 8080.
- **Tests and CI.** The test variable is `BOOKASPACE_TEST_DB_URL` (a JDBC URL without a database), with `BOOKASPACE_TEST_DB_USER`. It was `FBS_TEST_DB_SERVER`, and then `BOOKASPACE_TEST_DB_SERVER` as an ADO.NET string.

For monitoring and for other clients of the API:

- **Metrics and traces.** Every metric starts with `bookaspace.`, and not `fbs.`. The meter is `BookASpace`. The OpenTelemetry service name is `BookASpace`. Change dashboards and alerts. The response header with the trace ID is `X-BookASpace-Trace-Id`, and not `X-Fbs-Trace-Id`. See [Metrics](#metrics).
- **Routes.** `/t/{slug}/Units` and `/t/{slug}/Units/{id}` are now `/t/{slug}/teams` and `/t/{slug}/teams/{id}`. `/NominalRoll` is now `/roster`. Every API path is now lower case (`/Me/Telegram` is `/me/telegram`, and `/Facility/{name}/TimeSlots` is `/facility/{name}/time-slots`). Change `TELEGRAM_WEBHOOK_URL` to end in `/bot`, and any other client or monitor that calls the API. The Clerk webhook, `/webhooks/clerk`, was lower case already, so the endpoint in the Clerk dashboard stays as it is.
- **JSON fields.** The old names on the left, the new names on the right: `conduct` is `title`, `pocName` and `pocPhone` are `contactName` and `contactPhone`, `unitId`, `unitIds` and `units` are `teamId`, `teamIds` and `teams`, `group` (of a facility) is `category`, and `legacyClaimEnabled` (in the settings) is `claimingEnabled`. In the copy of a person's data (`GET /me/export`), a membership's `unit` is now `teamName`. The value `Unit` of a member's notification scope is now `Team`. The names in `errors[].name` of a validation error follow the field names.
- **Error codes.** The quota code `unit-limit` is now `team-limit`.
- **Problem details.** An error body is `{ title, status, detail?, code?, traceId, errors: [{ name, reason, code? }] }`, with the content type `application/problem+json`. The fields `type` and `instance` are gone. The `code` of a single error is also at the top. The codes of the generic rules (`NotEmptyValidator`, `PredicateValidator`, and the like) are gone: a rule has no code unless it has its own, such as `slug-taken`. The OpenAPI schemas are `Problem` and `ProblemError`.
- **JSON formats.** Times are ISO 8601 as Java writes them (`2026-01-02T03:04:05Z` for an instant, and the offset a time was sent with for a booking time), with the fraction only when there is one. IDs are the usual 36 characters, in lower case. Input is read strictly in these formats. The outbox payloads are camelCase.
- **OpenAPI document.** The schema names lost their `FbsWebApi` prefix, so a client generated from it has new type names. Generate it again.
- **Telegram messages.** The line `POC: <name>, <phone>` of a booking message is now `Contact: <name>, <phone>`. The booking's title is the line under the facility name, where the conduct was.

For the web app:

- **Directory.** The web app moved from `Fbs.WebApp/` to `web/`. In Cloudflare Pages, change the root directory setting to `web`. Check that the build command and the output directory still match what the project needs. The pnpm package is `bookaspace-web`, so `pnpm --filter bookaspace-web build` builds it.
- **Route.** The admin page for teams is `/t/:slug/admin/teams`. It was `/t/:slug/admin/units`.
- **Browser storage.** The app copies the keys it saved under earlier names (`fbs:*`, `custom-pocs`) to the new ones the first time it runs, so people keep their saved contacts and do not see the tour again.

Google Calendar: existing events keep their IDs. The event ID is the booking's ID without dashes, and the importer keeps every booking ID. A booking that is changed or cancelled after the switch updates or removes its event. The importer also copies `booking_calendar_events`, which says which version of each booking was sent.

What did not change: the routes other than the ones above, status codes, error codes with a meaning of their own, and the rules for who can do what.

### The names of the settings

Every setting of the .NET version has a new name. Durations are ISO 8601 now (`PT30S`, `PT2M`, `PT12H`, `P7D`), and not `00:00:30`. A setting that is not in the table has no
new name: it was removed, and the last column says what replaced it.

| Old | New | Notes |
| --- | --- | --- |
| `ConnectionStrings__db` | `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD` | A JDBC URL, such as `jdbc:mysql://host:4000/bookaspace?sslMode=VERIFY_IDENTITY`, and not `Server=...;Port=...`. Its `SslMode` is `sslMode` in the URL, with the values of MySQL Connector/J (`DISABLED`, `PREFERRED`, `REQUIRED`, `VERIFY_CA`, `VERIFY_IDENTITY`). `Maximum Pool Size` is `DATABASE_MAX_POOL_SIZE`, and `Connection Timeout` is `DATABASE_CONNECTION_TIMEOUT` |
| `ASPNETCORE_URLS`, `Urls`, `ASPNETCORE_HTTP_PORTS`, `HTTP_PORTS` | `PORT` (8080), `HOST` (`0.0.0.0`) | HTTP only |
| `ASPNETCORE_ENVIRONMENT`, `DOTNET_ENVIRONMENT` | `CORS_ORIGINS`, `COOKIE_SECURE`, `COOKIE_DOMAIN` | The environment decided the origins of the web app and the login cookie. Now they are settings. `CORS_ORIGINS` is the origins of the web app, separated by commas (`https://bookaspace.app` and `https://*.bookaspace.pages.dev` if not set, and `*.` in front of a host is any subdomain). `COOKIE_SECURE` is `true` if not set, and `false` allows signing in over http. `COOKIE_DOMAIN` is the domain of the cookie, such as `.bookaspace.app`, and without it the cookie is for the host that set it. Set the three to what the .NET version had in Production before the switch |
| `DataProtection__KeysPath` | `COOKIE_KEYS_PATH` | |
| `Telegram__Token` | `TELEGRAM_TOKEN` | |
| `Telegram__WebhookUrl` | `TELEGRAM_WEBHOOK_URL` | |
| `Telegram__WebhookSecret` | `TELEGRAM_WEBHOOK_SECRET` | |
| `Telegram__BotUsername` | `TELEGRAM_BOT_USERNAME` | |
| `Telegram__MessagesPerSecond` | `TELEGRAM_MESSAGES_PER_SECOND` | |
| `Telegram__BaseUrl` | | Removed |
| `Google__ServiceAccountJsonCredential` | `GOOGLE_SERVICE_ACCOUNT_JSON_BASE64` | |
| `Clerk__Issuer` | `CLERK_ISSUER` | |
| `Clerk__AuthorizedParties__0`, `__1`, ... | `CLERK_AUTHORIZED_PARTIES` | The origins, separated by commas |
| `Clerk__JwksUrl` | `CLERK_JWKS_URL` | |
| `Clerk__WebhookSecret` | `CLERK_WEBHOOK_SECRET` | |
| `Limits__MaxTenantsPerUser` | `LIMIT_TENANTS_PER_USER` | |
| `Limits__MaxActiveInvites` | `LIMIT_ACTIVE_INVITES` | |
| `Limits__MaxUnits`, `Limits__MaxTeams` | `LIMIT_TEAMS` | |
| `Limits__MaxFacilities` | `LIMIT_FACILITIES` | |
| `Limits__MaxMembers` | `LIMIT_MEMBERS` | |
| `Limits__MaxBookingsPerDay` | `LIMIT_BOOKINGS_PER_DAY` | |
| `Limits__DeletionGraceDays` | `TENANT_DELETION_GRACE_DAYS` | |
| `Outbox__PollInterval` | `OUTBOX_POLL_INTERVAL` | `PT10S` |
| `Outbox__LeaseDuration` | `OUTBOX_LEASE_DURATION` | `PT2M` |
| `Outbox__BatchSize` | `OUTBOX_BATCH_SIZE` | |
| `Outbox__MaxAttempts` | `OUTBOX_MAX_ATTEMPTS` | |
| `Outbox__Retention` | `OUTBOX_RETENTION` | `P7D` |
| `Outbox__TenantId` | `OUTBOX_TENANT_ID` | |
| `CalendarSync__InitialDelay` | `CALENDAR_SYNC_INITIAL_DELAY` | `PT2M` |
| `CalendarSync__Interval` | `CALENDAR_SYNC_INTERVAL` | `P1D` |
| `RateLimits__Enabled` | `RATE_LIMITS_ENABLED` | |
| `RateLimits__Limits__<policy>__PermitLimit`, `__WindowSeconds` | | Removed: the limits are the ones in [Deploying](#deploying) |
| `ForwardedHeaders__TrustedNetworks__0`, `ForwardedHeaders__ForwardLimit` | `TRUST_PROXY_HEADERS` | One switch, off if not set. See [Deploying](#deploying) |
| `Maintenance__ReadOnly` | `READ_ONLY` | |
| `Startup__ValidateDatabaseSchema` | `VALIDATE_DATABASE_SCHEMA` | |
| `Storage__TenantSlug` | `PHONE_TENANT_SLUG` | |
| `Metrics__DatabaseGauges__Interval` | `DATABASE_GAUGES_INTERVAL` | `PT30S` |
| `Import__Source` | `IMPORT_SOURCE_URL`, `IMPORT_SOURCE_USER`, `IMPORT_SOURCE_PASSWORD` | |
| `BOOKASPACE_TEST_DB_SERVER` | `BOOKASPACE_TEST_DB_URL`, `BOOKASPACE_TEST_DB_USER`, `BOOKASPACE_TEST_DB_PASSWORD` | |
| `OTEL_*` | `OTEL_*` | As they were |

### Behavior that differs from the .NET version

- **The OpenAPI document is a file**, `api/resources/openapi/v1.json`. The API serves it as it is, and nothing generates it. When an endpoint is added, removed or changed, change the file by hand, and then run `pnpm codegen` in `web/`. The test `OpenApiTests` fails when a route is registered and is not in the file, or is in the file and is not registered. It does not check the shapes of what is sent and received.
- **Settings are read from the environment alone.** `appsettings.json` files next to the application and user secrets are not read, `ASPNETCORE_*` variables have no effect, and `Logging__LogLevel__*` has no effect. Logback writes logs to the standard output in its own format, at `INFO` (`api/resources/logback.xml`). OTLP log export is opt-in with `OTEL_LOGS_EXPORTER=otlp`.
- **Telemetry** has the requests, the database statements, the calls to Telegram and Google (a span for each, and `http.server.request.duration` and `http.client.request.duration`), the JVM (`jvm.*`, in place of what .NET collected for its runtime), and the metrics of this system.
- **HTTP only.** There is no HTTPS listener, so no port 7172 as in the old launch profile. The port is `PORT`, and `Urls` and `ASPNETCORE_URLS` have no effect. Locally, the API is at `http://localhost:5204`.
- **`/health`** answers `GET` only. Point a health check at it with `GET`, such as `curl --fail http://127.0.0.1:8080/health`. There is no `/alive`.
- **Stopping.** On SIGTERM the API stops taking requests and gives requests under way up to five seconds to finish (the default of .NET is thirty seconds). The process exits with 143, as a JVM does when a signal stops it. The .NET version exited with 0.
- **Details of responses** that a client does not use: the order of headers differs, and there is no `Server: Kestrel` header.
