# Facility Booking System

## Get started

You need:

* JDK 21 (Gradle itself comes with the repository, as `./gradlew`; on Windows it is `gradlew.bat`)
* Node.js and pnpm
* Docker, for the database
* DevTunnel
* Telegram Bot Token

Create a tunnel:

```powershell
devtunnel create bookaspace -a -d "Facility Booking System";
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
the file to the API and to the web app, and so does `./gradlew :api:run` to the API.

```bash
cp .env.example .env
```

```
Telegram__Token=<YOUR_TOKEN_HERE>
Telegram__WebhookUrl=<YOUR_DEVTUNNEL_HERE>/Bot
Telegram__WebhookSecret=<A_RANDOM_STRING>
```

A setting is its key with `__` where the key has a `:`, so `Telegram:Token` is `Telegram__Token`. Anything set in the environment of the shell the API is
started from is used over the file.

`Telegram:WebhookSecret` is registered with Telegram and checked on every update to `/Bot`, so that only
Telegram can talk to the bot. Use 16 to 256 characters of `A-Z`, `a-z`, `0-9`, `_` or `-`, for example the
output of `openssl rand -hex 32`. The API won't start without it.

Bookings are copied to an organisation's Google Calendar, once it connects one, as a service account. Set its JSON key, in
base64, with `Google__ServiceAccountJsonCredential=<THE_KEY_IN_BASE64>` in `.env` (see
[Google Calendar](#google-calendar)). The API won't start without it, or without the Telegram settings above.

Start everything, which is the database (TiDB), the migrator that applies its schema, the API (on http://localhost:5204) and the web app
(on http://localhost:3000):

```bash
docker compose up --build
```

Or run the API and the web app yourself, and only the database in a container. The schema has to be applied before the API will start (see
[Database](#database)):

```bash
docker compose up -d tidb
./gradlew :migrator:run --args="apply --create-database"
./gradlew :api:run
pnpm install
pnpm --filter nuxt-app dev
```

`./gradlew :api:run` runs the API in Development, on http://localhost:5204 and against the TiDB at `127.0.0.1:4000`, as `docker compose` does. Another
address or database is `Urls` or `ConnectionStrings__db`, in `.env` or the environment. The migrator is given the same database, and
`ConnectionStrings__db` changes it.

The web app is built to sign people in with a phone number and a code on Telegram (what is deployed until the switch to accounts), or with Clerk, which
gives it the pages for accounts and organizations, `/t/{slug}`, for bookings, the timeline, and the admins of an organization. Which is decided when it
is built: see [`Fbs.WebApp/README.md`](Fbs.WebApp/README.md), which also says how its pages are checked in a browser.

## Database

Everything is kept in the database, on [TiDB](https://www.pingcap.com/tidb/), with SQL written by hand over JDBC (see `docs/adr/`). Its schema is
applied with the migrator, which the API never does itself:

```bash
export ConnectionStrings__db="Server=<host>;Port=4000;User ID=<user>;Password=<password>;Database=bookaspace;SslMode=VerifyFull"
./gradlew :migrator:run --args="diff"                        # what would change
./gradlew :migrator:run --args="apply"                       # make the tables match the entities
./gradlew :migrator:run --args="apply --create-database"     # the same, on a fresh server
./gradlew :migrator:run --args="apply --allow-destructive"   # also drop columns that are no longer used
```

(In PowerShell, `$env:ConnectionStrings__db = "..."` and `gradlew.bat`.) `diff` needs the database to be there already.

`diff` exits 2 if anything would change, but Gradle shows any exit code other than 0 as a failed build, so to see the 2, build the migrator once, and run it
as it is run in the image (`/app/bin/migrator`, see [Deploying](#deploying)):

```bash
./gradlew :migrator:installDist
migrator/build/install/migrator/bin/migrator diff; echo $?
```

`migrator --help` lists the other commands, and `migrator <command> --help` their options.

`apply` stops before dropping a column unless `--allow-destructive` is given, so read the `diff` first. Applying
also puts back a declared index that has gone missing.

The API needs `ConnectionStrings:db`, and refuses to start without it. At startup it checks that the database has every
table, column and index it needs, and refuses to start if not, so a version deployed before its schema was applied never
takes traffic. Extra columns and indexes are fine, so the previous version keeps working after the next one has been
applied. Turn the check off with `Startup:ValidateDatabaseSchema=false`.

What is booked with the phone number sign-in, and its users, facilities, roster and login codes, belong to the tenant
named by `Storage:TenantSlug` (`3sib` by default), which has to exist.

A facility is never booked twice, including by requests at the same moment: booking, or moving a booking onto a
facility, first locks the facility's row, then looks for a clash with a locking read. Cancelling keeps the booking,
marked as cancelled. Whoever made a booking never changes; changing one records who did, and the point of contact is
stored with the booking.

### Signing in with Clerk

With `Clerk:Issuer` (Clerk's Frontend API, such as `https://example.clerk.accounts.dev`) set, the
API also accepts Clerk session tokens as `Authorization: Bearer` tokens, alongside the Telegram code and cookie the app uses
today. `Clerk:AuthorizedParties` lists the origins of the apps that may use one, checked against the token's `azp` (it is
required), so a token issued to another app on the same Clerk instance is refused. The keys come from
`{Issuer}/.well-known/jwks.json` and are kept for an hour (`Clerk:JwksUrl` if they are elsewhere). Only RS256 is accepted, and a
token has to be signed, unexpired, from that issuer, and for someone.

Whoever signs in gets an account (`UserAccount`), made the first time they are seen from their token's `sub`, `email` and `name`
(add `email` and `name` as custom claims in Clerk's session token settings), kept up to date from it, and belonging to no
organisation until they are a member of one. `GET /Me` says who is signed in and which organisations they belong to. Enums are
written in words in JSON.

### Organisations

Anyone signed in with Clerk can make an organisation with `POST /Tenants` (`name`, `slug`, and optionally `timeZone`, an IANA
name that is UTC if left out, and `defaultCountryCode`), and becomes its admin. The slug is its address, `/t/{slug}`: lower case
letters, digits and hyphens, 3 to 63 of them, starting and ending with a letter or digit. Some words, such as `api` and `admin`,
are kept back. Nobody can make more than `Limits:MaxTenantsPerUser` (3) themselves, and a slug that is taken is a 409.

Everything that belongs to an organisation is under `/t/{slug}`, and the organisation is found from the address, never from what
is sent. Only an active member gets in. Someone who isn't a member, or has left, is told there is no such organisation, the same as
for an address that isn't one, so addresses can't be tried to find which exist; someone waiting to be let in gets a 403 saying so,
and so does anyone in an organisation that has been suspended. `GET /t/{slug}` says what the organisation is and who the caller is
in it, and `PUT /t/{slug}/Me` changes what they are called in it (`displayName`). `GET` and `PUT /t/{slug}/Settings` are for
admins: name, time zone, calling code, the length of a slot (15, 30 or 60 minutes) and whether people who join with an invite wait
to be approved (they do unless it's turned off).

What somebody is called in an organisation, which is what everyone in it sees, is the organisation's own. It starts as the name
on their account (its email if it has none) when they make or join it, unless they give another when they join, and they or an
admin can change it. While it is still the name on their account it follows that name: one changed with Clerk is changed in
every organisation where they are called by the old one, apart from those they have left, and each of those writes down that
they did (`member.renamed`). A name made different, such as a rank in front, stays as it is.

Admins manage what the organisation is made of, all under `/t/{slug}`:

- Units: `GET /Units` (every member, as it is what people pick from), and `POST /Units`, `PUT /Units/{id}`, `DELETE /Units/{id}`
  for admins. A unit can't be deleted while people are in it or bookings were made for it; one that goes takes the access it
  gave to facilities with it.
- Facilities: `GET /Facilities`, `POST /Facilities`, `PUT /Facilities/{id}` (which replaces who can book it), `DELETE
  /Facilities/{id}`. A facility is available to everyone, or to the units listed, which have to be the organisation's own. One
  that anything was booked on (cancelled or not) can't be deleted.
- Members: `GET /Members` (`?includeRemoved=true` for those who have left), `POST /Members` and `PUT /Members/{id}`.
  Adding someone is by phone number, and they are unclaimed until they sign in. A phone number with a plus (or 00) is taken
  as it is, and one without is in the organisation's country. `PUT` sets their name, phone, unit, role (`Member` or `Admin`),
  whose bookings they hear about (`None`, `Unit`, `All`), and `membership`: `In` lets them in (or lets someone waiting in),
  `Removed` takes them out. The organisation always keeps an admin: the change that would take the last one is a 409.

Members book under `/t/{slug}` too:

- `GET /Facilities/Bookable` is what the caller can book: what is available to everyone, and what their unit has been given
  (admins can book anything).
- `POST /Bookings` books one or more `slots` (`facilityId`, `startDateTime`, `endDateTime`; up to 50) with the same
  `conduct`, `description` and point of contact (`pocName`, `pocPhone`, written on the booking as they are). All of them, or
  none if any clashes (a 409 that says which slot, and with what). Times have to be in the future and on the organisation's
  slot length (15, 30 or 60 minutes) in its time zone, whichever offset they are sent in.
- `GET /Bookings` lists bookings, earliest first, cancelled ones left out. With no `from` and no `to`, every one of
  them. With a window (`from` and `to`; if only one is given the other is 31 days away; at most 93 days), those that
  share any time with it. Also `facilityId`, `bookedBy`, and `mine=true`. `GET /Bookings/{id}` reads one.
- `PUT /Bookings/{id}` changes what it says and, if both are given, its time; `DELETE /Bookings/{id}` cancels it, and the
  booking is kept. Their booker, anyone in the booker's unit, and admins can. A booking that is over can't be moved, and one
  that has started can only have its end changed. Whoever made a booking never changes.

A facility is never booked twice at once, whichever way it is booked: booking, and moving a booking, lock the facility's row
and then look for a clash with a locking read (see Database). When a lot of requests are after the same facility, TiDB can turn
one away ("pessimistic lock retry limit reached", or a deadlock), so a booking that was turned away is run again, up to five times.

People join with a link an admin shares in a chat, as there is no email:

- `POST /t/{slug}/Invites` makes one (`role`, `unitId`, `expiresInDays` from 1 to 30, `maxUses` from 1 to 100), and returns its
  `token` **once**: only a SHA-256 of it is kept, so it can't be shown again. `GET /t/{slug}/Invites` lists the latest 100 and
  whether each is still `Active`, `Expired`, `Revoked` or `UsedUp`, and `DELETE /t/{slug}/Invites/{id}` stops one. An
  organisation can have `Limits:MaxActiveInvites` (20) going at once.
- Whoever has the token signs in and `GET /Invites/{token}` says where it leads. A link that doesn't work, for any reason, is a
  404, so the reasons can't be told apart. `POST /Invites/{token}/Accept` joins (`displayName` if they want another than
  their name with Clerk). With `requireApproval` (the default) they are `Pending` and get a 403 from `/t/{slug}` until an admin lets
  them in (`PUT /t/{slug}/Members/{id}` with `membership: In`); otherwise they are `Active` at once. A use is taken in the
  statement that checks there is one left, so a link lets in no more than `maxUses` however many join together. Joining again
  changes nothing, and somebody an admin removed can't come back with a link, only be let back in by an admin.

Telegram is where a person is told about bookings, connected to their account from the app:

- `POST /Me/Telegram/Link` makes a link to open in Telegram (`https://t.me/<bot>?start=<token>`), which works once, for ten
  minutes; a new one replaces it, and the chat that is connected stays until the new one is opened. Opening it starts the bot, which is
  told whose account it is by the token, and the chat is then theirs. `GET /Me/Telegram` says whether one is connected, and
  `DELETE /Me/Telegram` disconnects it. The bot only takes a token in a private chat. A chat belongs to one account: connecting it
  to another takes it from the first. `Telegram:BotUsername` names the bot in the link, and is asked of Telegram if it isn't set.
- A member is told in the chat their account connected, and otherwise in the one their phone number was linked to before, so
  people carried over from before are told as they were. Somebody waiting to be let in, or who has left, is told nothing.
  Somebody who is in more than one organisation is told which one a booking is in.

**Claiming** moves people from the old sign-in (phone number and a Telegram code) to Clerk accounts. The import from the
previous version made them `Unclaimed` members with no account, and kept the Telegram chat the old version sent their codes
to (`LegacyChatId`). A signed-in user claims their member row like this:

1. `GET /Claims/{slug}` checks they can (404 if claiming is off, or they are a member already).
2. `POST /Claims/{slug}/Start` returns `https://t.me/<bot>?start=claim_<token>`, valid once for ten minutes.
3. They open it in Telegram. The bot gives their account the unclaimed member whose `LegacyChatId` is the chat it came from,
   and connects that chat for notifications.

The member keeps its phone, unit and notification scope, but its role is always **member**, even for old admins: the old bot
let anyone link their chat to another person's number, so the chat is not trusted with admin rights. Make the admins with
`/app/bin/migrator promote-admin --tenant 3sib --phone +6591234567` once they have claimed.
`Tenant.LegacyClaimEnabled` is on for organisations the importer made, and can be turned off but not back on. See
[Cutover 2](docs/runbooks/cutover-2-accounts.md).

When somebody deletes their Clerk account, Clerk tells `POST /webhooks/clerk` (subscribe it to `user.deleted`, and set the
endpoint's signing secret as `Clerk:WebhookSecret`, the `whsec_...` value). Webhooks are signed with Svix: one without a valid signature
over its ID, time and body, or older than five minutes, is a 401, and none are accepted without the secret (503). The account is
erased: its name and email are cleared, its places are made former members (no name, phone or chat, not an admin, not told
anything), and its Telegram link is removed. Bookings stay, with who made them shown as "Former member". The point of contact
typed on a booking is part of the booking and stays. Being told twice, or about someone who never signed in, changes nothing. If it
was the only admin of an organisation, the API logs a warning, and `promote-admin` makes another.

### What admins have done

`GET /t/{slug}/Audit` (admins only) says what has been done to an organisation, the latest first: its settings changed, units and facilities added, changed
and deleted, invite links made and stopped, people added by phone number, joining with a link, being let in or turned away, changed (name, phone number, unit,
role, whose bookings they are told about), removed and let back in, or taking over their places from before accounts, and it being made, and suspended or made
available again by whoever runs the system. Each says who did it, what was done in words, and what it was done to. `limit` (50, at most 200) and `before` (the `at` of the last one seen) page back through it. Nothing is written for
a change that was refused or that changed nothing.

An entry has no name of a person in it: who did it, and who it was done to, are kept as who they are in the organisation, and turned into names when it is
read, so that when somebody's account is erased they are a former member here too, and what they did stays.

### Deleting an organisation

An admin of an organisation can delete it, in two steps so that a mistake can be undone. `POST /Tenants/{slug}/Deletion` with `{ "confirm": "<the slug>" }`
(typing its address, to say they mean it) makes it **pending deletion**: nobody in it can use it (a 403 with the code `pending-deletion`, and its invite
links look as if they were never there), nothing is deleted, and `GET /Me` tells the people in it, in `tenantStatus` and `deleteAfter`, that it is to be deleted and
when. Any admin of it can take it back with `DELETE /Tenants/{slug}/Deletion` until it has been deleted for good, even after the time is up, and it is as it was.
`Limits__DeletionGraceDays` (30) is how long from asking until it can be deleted for good. Only an organisation that is active can be asked to be deleted (not one that
is suspended, or that is to be already), and one that is to be deleted can't be suspended: `suspend` says so and exits with 1. Both are written in its history.

Nothing is deleted for good until `purge-tenants` is run, which deletes the organisations that are due, and everything of them (accounts stay), by
their ID, in a transaction for each; run it on a schedule. `--dry-run` says what it would delete, `--tenant <slug>` is for one, and `--early` with it deletes one
that an admin has asked to be deleted before the time is up, for when somebody has to be erased sooner. See [the runbook](docs/runbooks/offboarding.md).

### Getting a copy of the data

Anybody signed in can download what is kept about them, `GET /Me/Export`, as a JSON file: their account (name, email), the Telegram chat they connected, every
organisation they are, or were, or asked to be in (with the name, phone number and unit they have there), and every booking they made, cancelled ones and
the point of contact written on each included. What they changed or cancelled of somebody else's booking is only said to have been, and when: what it was for
is not theirs. Nothing about anybody else is in it.

An admin can download everything of their organisation, `GET /t/{slug}/Export`: its settings, units, facilities, everybody in it (removed ones and phone numbers
included), every booking (cancelled ones, and who to contact, included), the invite links that were made (never the links, only a hash of each is kept),
and its history. As it has everybody's phone number, taking a copy is written in its history. Both are limited (`export`, above), and neither deletes anything:
deleting is [offboarding](docs/runbooks/offboarding.md).

### Running the system: looking at and suspending organisations

Anybody can make an organisation, so whoever runs the system can stop one being used. From the migrator, which is in the image:

```bash
/app/bin/migrator list-tenants            # slug, name, status, how many people, how many bookings in the last day
/app/bin/migrator suspend --tenant some-org
/app/bin/migrator unsuspend --tenant some-org
```

Nobody in a suspended organisation can use it, its admins included: everything under `/t/{slug}` is a 403 with the code `unavailable` (the web app says it
has been paused, and to ask its admins), and it looks as if its invite links were never there, so nobody can join. Nothing is deleted, and `unsuspend`
puts it back as it was. Doing either twice changes nothing. Both exit with 1 if there is no such organisation.

**Nothing is sent for it either**, and the same goes for an organisation that is to be deleted. The outbox doesn't take messages of an organisation that isn't
active: Telegram notifications about it are skipped (marked `Skipped`, and not sent later if it is made active again, as they are about what happened then), and
calendar messages wait, untried, and go when it is active again, so its calendar catches up. Nothing is added to its calendar by the daily check either. A message
that the dispatcher had taken at the moment it was suspended is still stopped before Telegram is asked. (Replies to somebody who asks the bot something, such as
connecting Telegram, are not about an organisation, and are still answered.)

### Outbox

Work that follows a change, such as telling people about it, is written to the `OutboxMessage` table in the same
transaction as the change, so it is neither lost when the change is kept nor left behind when it isn't. A background
dispatcher (`OutboxDispatcher`) takes the messages that are due, has the handler for their type do them, and puts back the
ones that fail, 5 seconds later the first time and twice as long each time up to 15 minutes, until they have been tried
`Outbox:MaxAttempts` times (8), when they are kept as `Dead`, with the error, rather than tried again. Handlers have to be
safe to repeat.

TiDB has no `SKIP LOCKED`, so messages are taken with a lease, in a single statement: any number of API instances can run
at once, as they do while a new version starts, and a message that an instance died holding is taken over when its lease
(`Outbox:LeaseDuration`, 2 minutes) runs out. Only whoever holds the lease can say the message is done or failed. Messages
that are done are removed after `Outbox:Retention` (7 days). `Outbox:PollInterval` (10 seconds) is how long an idle
dispatcher waits before looking, for messages written by another instance, and `Outbox:TenantId` limits it to one tenant.

Telling people about bookings on Telegram goes through the outbox: whoever made the booking,
plus those who asked to hear about everyone's bookings or their unit's, once each. Bookings made together are one message
that lists them, not one for each. People with no Telegram are left out, and so are those who have blocked the bot; a
Telegram outage is tried again later without telling twice the people who were told already. Times are in the tenant's
time zone. Sending is kept to `Telegram:MessagesPerSecond` (25) across everything, as Telegram allows a bot about 30.

### Google Calendar

A tenant can have a Google Calendar its bookings are copied to, one way: what is in the calendar is never read back. The
`CalendarConnection` table says which (`CalendarId`, which the service account in `Google:ServiceAccountJsonCredential`
must have been given access to). While its `Status` is `Active`, every booking made, changed or cancelled writes an
outbox message, and `CalendarBookingSync` sends the booking as it is when the message is handled, so retries and messages
handled out of order can't send old news. The event's ID is the booking's ID without dashes, as it was when bookings
were kept in the calendar, so events already there are updated rather than added again, and cancelling removes them.

Google refusing the calendar (401, 404, or 403 for anything but the rate limit) marks the connection `Failed`, with the
error in `LastError`, and stops sending to it until someone puts it right and sets it `Active` again. Anything else, such
as a rate limit or a problem at Google, is tried again like any outbox message. `BookingCalendarEvent` records which
version of each booking was sent. `CalendarReconciler` finds bookings that aren't in the calendar as they are now, and
sends them, every `CalendarSync:Interval` (24 hours), which is also how a calendar connected after bookings were made gets
them. Bookings that ended over a week ago are left alone.

### Metrics

The API sends metrics with OpenTelemetry to wherever `OTEL_EXPORTER_OTLP_ENDPOINT` points (with `OTEL_EXPORTER_OTLP_HEADERS` and
`OTEL_SERVICE_NAME` as usual, for a hosted collector); locally, nothing is sent until you point it at a collector of your own. There are those for requests (rate, duration,
how many failed), and the ones of this system, in the meter `BookASpace`, which are the ones below. Nothing is collected about the JVM (memory, garbage collection, threads)
or the HTTP clients unless it is added to the process, such as with the [OpenTelemetry Java agent](https://opentelemetry.io/docs/zero-code/java/agent/). In Prometheus
a name has its dots as underscores, a unit on the end and `_total` on counters: `bookaspace.outbox.messages` is `bookaspace_outbox_messages_total`, and `bookaspace.db.query.duration`
is `bookaspace_db_query_duration_seconds`.

None is for one organisation, so the number of lines doesn't grow as they do, and the tags are ours (a type of message, an outcome), never what somebody typed. To find out
which organisation it is, look in the audit log, at the `OutboxMessage` table, or at `list-tenants`.

| Metric | Tags | What it says |
| --- | --- | --- |
| `bookaspace.outbox.pending` (gauge) | `type` | Messages due and not handled yet |
| `bookaspace.outbox.oldest_due.age` (gauge, seconds) | `type` | How long ago the oldest of them should have been handled. Growing means what is sent isn't getting there |
| `bookaspace.outbox.dead` (gauge) | `type` | Messages given up on and kept to see what failed (`LastError`). Anything but 0 needs looking at |
| `bookaspace.outbox.held` (gauge) | | Messages waiting because their organisation is suspended, or is to be deleted |
| `bookaspace.outbox.messages` | `type`, `outcome` | What became of each message: `done`, `retry`, `dead` (`type` is `unknown` for one given up on because its dispatcher kept stopping) or `skipped` |
| `bookaspace.outbox.handle.duration` (seconds) | `type` | How long a message took to handle, whether or not it worked |
| `bookaspace.telegram.messages` | `result` | One for each person: `sent`, `blocked` (they stopped the bot, which is normal) or `failed` (tried again later) |
| `bookaspace.telegram.send.duration` (seconds) | | How long Telegram took to take a message, not counting waiting to keep to its limit |
| `bookaspace.calendar.connections.failed` | | Calendars Google refused, which stopped being sent to |
| `bookaspace.calendar.connections` (gauge) | `status` | Calendars by status: `Active`, `Failed`, `Disabled` |
| `bookaspace.db.query.duration` (seconds) | `operation` | How long a statement took: `select`, `insert`, `update`, `delete`, `begin`, `commit`, `rollback` or `other` |
| `bookaspace.db.query.errors` | `operation` | Statements that failed |
| `bookaspace.db.transaction.retries` | `reason` | A transaction run again because the database turned it away: `lock_retry_limit`, `deadlock`, `lock_wait_timeout` or `write_conflict` |
| `bookaspace.db.transaction.given_up` | `reason` | The same, still turned away after the last go, which is somebody who got an error |
| `bookaspace.bookings.made`, `.changed`, `.cancelled` | | Bookings, one for each slot |
| `bookaspace.bookings.clashes` | | Requests to book or move refused because somebody else has the time |
| `bookaspace.quota.refusals` | `limit` | An organisation at a limit: `team-limit`, `facility-limit`, `member-limit` or `booking-limit` |
| `bookaspace.auth.failures` | `reason` | Session tokens that were sent and refused: `expired`, `not_yet_valid`, `signature`, `unknown_key`, `issuer`, `azp`, `subject` or `invalid`. Having none isn't a failure |
| `bookaspace.webhooks.received` | `type`, `result` | Clerk's webhooks: `accepted`, `invalid_signature` or `not_configured`. A type that isn't one of Clerk's is `other`, and one that wasn't signed is `unknown` |
| `bookaspace.rate_limit.rejections` | `policy` | Requests refused for being too many, by which limit |
| `bookaspace.tenants` (gauge) | `status` | Organisations: `Active`, `Suspended`, `PendingDeletion` |
| `bookaspace.members` (gauge) | `status` | People in organisations, by status |
| `bookaspace.tenants.created`, `bookaspace.accounts.created`, `bookaspace.accounts.erased` | | Organisations made, people who signed in for the first time, and accounts erased after Clerk said they were deleted |
| `bookaspace.invites.used` | `outcome` | Joining with a link: `joined`, `waiting` (for an admin), `already_in`, `full`, `unusable` (ended, revoked or used up) or `not_found` |
| `bookaspace.claims.completed`, `bookaspace.telegram.linked` | | People who took over their place from before accounts, and Telegram chats connected to an account |

What is worth being told about:

- **`bookaspace.outbox.dead` above 0**, or **`bookaspace.outbox.oldest_due.age` over five minutes**, which is Telegram or Google being down, or the API not running its dispatcher. Sending is
  the part nobody sees fail.
- **`bookaspace.db.transaction.given_up` going up at all** is somebody who got an error, and **`bookaspace.db.transaction.retries` going up a lot** is the database being fought over.
  Along with **`bookaspace.db.query.errors`** and the 99th percentile of **`bookaspace.db.query.duration`** (over a second), this is TiDB not coping.
- **`bookaspace.calendar.connections{status="Failed"}` going up**: an organisation's calendar was refused, and stays that way until somebody puts it right.
- **`bookaspace.telegram.messages{result="failed"}` as a share of what is sent**. `blocked` is people who left, and isn't a problem.
- **`bookaspace.auth.failures{reason="unknown_key"}` or `{reason="azp"}`**: Clerk's keys aren't being fetched, or the web app is at an address `Clerk:AuthorizedParties` doesn't have. `expired` is
  normal, as people leave tabs open. **`bookaspace.webhooks.received{result="invalid_signature"}`** is the wrong `Clerk:WebhookSecret`, or someone trying.
- **`bookaspace.rate_limit.rejections` and `bookaspace.quota.refusals`** suddenly high: somebody is trying to fill the system, or a limit is too low for what people do.
- For whether it is being used: the rate of **`bookaspace.bookings.made`**, **`bookaspace.tenants.created`** and **`bookaspace.accounts.created`**, and **`bookaspace.tenants{status="Suspended"}`**.

The gauges are read from the database every `Metrics__DatabaseGauges__Interval` (30 seconds, and `00:00:00` turns it off), not when they are scraped, so a scrape isn't a
query, and they are the same for every instance, so with more than one, take the largest of them and not the sum. The counters are for one instance each, so add them up.
A gauge says nothing until the first look, and keeps the last one when the database can't be reached, which is what the health check is for.

## Testing

The tests use JUnit 5 and run the API for real, on a server of its own on a random port, with Google Calendar and Telegram faked, so they
need no secrets. The database they use is [TiDB](https://www.pingcap.com/tidb/), as production's is, because it reads
inside transactions differently to MySQL. They start it in a container (with Testcontainers), so all they need is Docker,
and every run creates, and drops, a database of its own on it.

```bash
./gradlew test
```

To use a TiDB that is running already, such as the one of `docker compose up -d tidb`, name its server (without a database) in `BOOKASPACE_TEST_DB_SERVER`, and Docker
isn't needed:

```bash
BOOKASPACE_TEST_DB_SERVER='Server=127.0.0.1;Port=4000;User ID=root' ./gradlew test
```

JUnit doesn't run a `@Test` method that returns a value, and a Kotlin `fun x() = runBlocking { ... }` returns whatever its last expression is, so there is a test in
each project that fails, naming the method, if there is one.

## Deploying

The API answers `GET /health` with `Healthy` in every environment. Point the host's health check at it (port
8080). The image includes `curl` because hosts like Coolify run the health check inside the container, and Coolify
only replaces the old container once it passes.

`/health` also checks that the database answers, so a version that can't reach it is not put in place of the one that is
running, and says nothing more than `Healthy` or `Unhealthy`. The image carries the migrator too, so a hook that
runs in the container can apply the schema before the version starts: `/app/bin/migrator apply`.

Nothing is sent anywhere until `OTEL_EXPORTER_OTLP_ENDPOINT` is set to a collector, such as Grafana Cloud's or one of your own, with `OTEL_EXPORTER_OTLP_HEADERS` for
whatever it needs to let it in. Then the metrics in [Metrics](#metrics) are sent, and are worth putting alerts on before the first organisation other than 3SIB is let in.

Behind a proxy such as Coolify's, the client's address and scheme come in `X-Forwarded-For` and `X-Forwarded-Proto`, which are only
believed from a proxy in a private range (`10/8`, `172.16/12`, `192.168/16`, loopback and `fc00::/7`), and only the last hop of them
(`ForwardedHeaders__ForwardLimit`, 1). Somebody who reaches the API directly can't say they are somebody else with a header. Change the
ranges with `ForwardedHeaders__TrustedNetworks__0`, `__1`, and so on, for example when a proxy is somewhere else, and raise the limit to 2 if there are
two proxies in front, such as Cloudflare and then Coolify's.

Some things are limited, so that being reachable by anyone doesn't make them a way to fill the database or to guess: making an
organisation (10 an hour, for each person), looking at and using links to join or to claim a place (30 in 10 minutes, for each person), making links for
connecting Telegram (20 in 10 minutes, for each person), downloading a copy of data (5 in 10 minutes, for each person) and Clerk's webhooks (120 a minute, for each address). More than that is a 429 with `Retry-After`.
Change one with `RateLimits__Limits__join__PermitLimit` and `RateLimits__Limits__join__WindowSeconds` (the names are
`create-organization`, `join`, `link-telegram`, `export` and `webhook`), or turn them all off with `RateLimits__Enabled=false`. People at one address, such as a whole office
on one network, are not one person: what is for a person is counted for their account.

What an organisation can have, and make in a day, is limited too, so that one can't use up what all of them share: `Limits__MaxTeams` (50),
`Limits__MaxFacilities` (100), `Limits__MaxMembers` (500, counting those waiting to be let in and those added by phone number, and not those removed) and
`Limits__MaxBookingsPerDay` (1000 made in the last 24 hours, counting those cancelled, and counting each slot of a batch). Going over is a 403 whose error code says
which (`team-limit`, `facility-limit`, `member-limit` or `booking-limit`), and a batch is made whole or not at all. Somebody who is refused joining with a link,
or letting somebody back in, doesn't use up the link. They are looked at just before something is made, so a number made at the same moment can go a little over.

`Maintenance__ReadOnly=true` makes the API read only: everything can be read and anything that changes something answers 503,
for while the data is being moved.

Set `Telegram__WebhookSecret` (see above) in the environment before deploying. The API registers it with
Telegram on startup and rejects bot updates that don't carry it.

Login cookies are encrypted with a key kept in the directory `DataProtection__KeysPath` names, as the file `bookaspace-cookie-key.txt`. The Docker image keeps it in `/app/keys`, so
mount a persistent volume at that path or every redeploy generates a new key and logs everyone out. The volume has to be writable by the user the image runs as (1654).

The image starts the API with `/app/bin/api`, which is its entrypoint, and has the migrator as `/app/bin/migrator`. The API serves HTTP on port 8080 (`ASPNETCORE_HTTP_PORTS`), and has
no HTTPS: that is for the proxy in front of it. It reads its settings from the environment alone. The Java heap is 75% of the container's memory (`JAVA_OPTS` changes the options
of the JVM).

## Moving from the .NET version

The API was written in .NET (ASP.NET Core with FastEndpoints and SqlSugar) and is now written in Kotlin, in `api/`, with the migrator in `migrator/`. It is meant to be
swapped in for the old one, and almost nothing about a deployment changes.

What does not change:

- **The database server and the way to it.** The same TiDB, and the same connection string form. The tables are not the same as the .NET version's (see below).
- **Settings.** The same environment variables (`ConnectionStrings__db`, `Telegram__*`, `Clerk__*`, `Google__*`, `Limits__*`, `RateLimits__*`, `OTEL_*`, and the rest of what is
  in this file), and the same connection string, in the ADO.NET form (`Server=...;Port=4000;User ID=...;Password=...;Database=bookaspace;SslMode=VerifyFull`), as
  `ASPNETCORE_ENVIRONMENT` and `ASPNETCORE_HTTP_PORTS` still decide what they did.
- **The API.** The same routes, status codes, error codes and problem details, apart from the renames below. The web app changes with them.

What changes:

- **The database.** The tables have new names and shapes (plural snake_case names, real foreign keys, a JSON outbox payload), made by Flyway migrations in
  `api/src/main/resources/db/migration`. `migrator apply --create-database` runs them, and `migrator diff` prints what the tables in the code need that the database lacks
  (exit code 2 when there is something). The API refuses to start on a database that is behind or differs. The data of the .NET version is moved by the importer, `bookaspace-import`.
- **Words.** Military terms became generic ones: unit is team (`/Teams`, `teamId`, `teamIds`, `teams`, `team_id`), conduct is title, POC is contact (`contactName`, `contactPhone`), the
  nominal roll is the roster (`/Roster`), and a person has a name instead of a rank and name. The setting `Limits__MaxUnits` is `Limits__MaxTeams` (`Limits:MaxTeams`), and the quota error code `unit-limit` is `team-limit`.
- **Names that came from Fbs.** Names a deployment or a client can see: the metrics are `bookaspace.*` and not `fbs.*`, and the meter is `BookASpace` and not `Fbs.WebApi`; the header is
  `X-BookASpace-Trace-Id` and not `X-Fbs-Trace-Id`; the session cookie is `bookaspace_session` and not `fbs_session`; the key file is `bookaspace-cookie-key.txt`; the default database is
  `bookaspace`; the image is `bookaspace`; the test variable is `BOOKASPACE_TEST_DB_SERVER` and not `FBS_TEST_DB_SERVER`; the OpenTelemetry service name is `BookASpace`; the Docker
  image's entrypoints are as below.

- **The container.** The entrypoint is `/app/bin/api` and not `dotnet Fbs.WebApi.dll`, and the migrator is `/app/bin/migrator` and not `dotnet Fbs.DbMigrator.dll`, with the same
  commands, options and exit codes (`/app/bin/migrator apply --create-database`). Whatever runs the migrator before a deploy, or runs the container with a command of its own, has
  to be changed. The image is built with `docker build -t bookaspace .`, still runs as user 1654, and listens on port 8080. It starts a JVM, which is healthy a couple of seconds after it starts (about 2 seconds here, against a TiDB on the same machine).
- **Phone number sign-in.** The cookies that the .NET version gave people can't be read, as they were encrypted with ASP.NET Data Protection, so everybody who signs in with a phone number
  and a code on Telegram signs in once more. (Signing in with Clerk is not affected.) The key the new version uses is a new file, `bookaspace-cookie-key.txt`, in `DataProtection__KeysPath`
  (`/app/keys` in the image), and what the .NET version left there is not read. Keep the volume, or this happens again at every deploy.
- **The OpenAPI document is a file**, `api/src/main/resources/openapi/v1.json`, which is served as it is, and nothing generates it any more. When an endpoint is added, removed or changed, change
  the file by hand, and then `pnpm codegen` in `Fbs.WebApp`. A test (`OpenApiTests`) fails when a route is registered and isn't in the file, or is in it and isn't registered; it doesn't look
  at the shapes of what is sent and received, so those are yours to keep right.
- **Settings are read from the environment alone.** `appsettings.json` and user secrets next to the application are not read, and `Logging__LogLevel__*` has no effect: logs are written to the
  standard output by Logback, in its own format, at `INFO` (`api/src/main/resources/logback.xml`). They are not exported with OpenTelemetry, as the .NET version could (no OTLP log export);
  metrics and traces are.
- **Telemetry** has the requests (`http.server.request.duration` and a span for each) and the metrics of this system, all as they were, but not the metrics that .NET collected by itself for
  the runtime (garbage collection, the thread pool) and for the HTTP clients.
- **HTTP only.** There is no HTTPS listener, so no port 7172 as in the old launch profile, and an HTTPS address in `Urls` or `ASPNETCORE_URLS` is ignored with a warning in the log.
  The web app's address for the API is `http://localhost:5204` locally.
- **`/health`** answers `GET`, `POST`, `PUT` and `DELETE`, but not `HEAD`, `PATCH` or `OPTIONS` (a 405), which the .NET version answered too. Point a health check at it with `GET`, such as
  `curl --fail http://127.0.0.1:8080/health`. `/alive` is still only there in Development.
- **Stopping.** On SIGTERM the API stops taking requests and gives those under way up to five seconds to finish (.NET's default is thirty). The process exits with 143, as a JVM does when it is stopped by a signal, where the .NET version exited with 0.
- **Details of responses** a client wouldn't use: a response that Kestrel sent in chunks has a `Content-Length`, the order of headers is different, and there is no `Server: Kestrel` header.
- **`Telegram__BaseUrl`** is new and optional: where the Telegram Bot API is, `https://api.telegram.org` unless it is set. It is for pointing a run at a stand-in for Telegram, as the tests do.
