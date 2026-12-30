# bookaspace-import

This tool copies the data of the .NET version of BookASpace into a database that has the new schema.

It reads the old database and never changes it. It writes to the new database through the API's own repositories, so the copied rows look like rows that the API made.

You run it once for the cutover. You can run it again before the cutover, to pick up what people changed in the old system. It is safe to run again.

## What you need

- The new database, with the schema applied. The importer does not make the schema. If the schema is missing or is not the one this version needs, the importer stops and tells you to run the migrator.
- The old database, as a connection string. Give the importer a login that can only read (`SELECT`). The importer sends only `SELECT` statements, from a fixed list in the code. On MySQL it also asks the server for a read-only transaction, so the server refuses any write. TiDB cannot do that: it refuses the request, or ignores it when a setting turns it into a no-op. On TiDB, a login that can only read is the only safeguard that the server enforces. The report says so when it applies.
- Both connection strings are in the ADO.NET form that the API reads: `Server=host;Port=4000;User ID=name;Password=...;Database=name`. Each one must name a database. The importer never prints a connection string.

## How to run it for the cutover

1. Migrate the new database: `migrator apply --create-database`.
2. Do a dry run. It reads the old database, maps every row and compares it with the new database. It writes nothing.
3. Read the report. Look at the failed rows and the notes. Fix the old data, or decide that you accept the loss.
4. Run the import without `--dry-run`.
5. Read the report again. A failed row is not copied. Its children fail too, because they have no parent.
6. Stop the old system, so that nobody changes it. Run the import a last time to pick up the latest changes.
7. Check the new database. Then switch the API over.

Run the importer while the old system is still in use only for steps 2 to 5. Between the last run and the switch, nobody may use the new system. A run that comes after people started to use the new system can overwrite their changes. The importer compares each row with the old one and updates every row that is different.

The old system also sends Telegram messages and writes to Google Calendar from the outbox. Stop it before the last run. If both systems run, a message may go out twice.

```sh
export IMPORT_SOURCE_URL='jdbc:mysql://old-db:4000/<old database>'
export IMPORT_SOURCE_USER=reader
export IMPORT_SOURCE_PASSWORD=...
export DATABASE_URL='jdbc:mysql://new-db:4000/bookaspace'
export DATABASE_USER=app
export DATABASE_PASSWORD=...

bookaspace-import --dry-run
bookaspace-import
```

In a container of the image, the command is `java -jar /app/importer.jar`. In the repository, use `./kotlin run -m importer -- --dry-run` with the same variables.
To try it on your own machine with `docker compose`, set the `IMPORT_SOURCE_*` variables in the shell or in `.env`, and run `docker compose --profile import run --rm importer --dry-run`. The `importer` service of `compose.yaml` is not started by `docker compose up`.

The README of the repository has the same steps for an operator, with the settings and names that change for the new system: [Moving from the .NET version](../README.md#moving-from-the-net-version).

| Option | Meaning |
| --- | --- |
| `--source-url <JDBC URL>`, `--source-user`, `--source-password` | The old database, which the URL names. They can also be the variables `IMPORT_SOURCE_URL`, `IMPORT_SOURCE_USER` and `IMPORT_SOURCE_PASSWORD`. Prefer the variables: other users of the machine can see arguments. |
| `--database-url <JDBC URL>`, `--database-user`, `--database-password` | The new database, which the URL names. They can also be the variables `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD`, the ones the API reads. |
| `--dry-run` | Read, map and compare. Write nothing. Print the same report. |

The importer refuses to run when the old and the new database are the same one.

## How it works

The importer copies the tables in the order that rows refer to each other: accounts, organizations, teams, members, facilities, bookings, calendar rows, invites and claim tokens, Telegram, roster, login codes, outbox, audit.

- Every row keeps its ID. IDs are in links, in Google Calendar events and in Telegram links, so they must not change.
- The importer works in chunks of 1000 rows. For each chunk it looks up the rows that exist with one query. Then it writes the chunk in one transaction: one `UPDATE` for each row that changed, and the new rows together, in `INSERT` statements of many rows. If a chunk fails, it tries again in halves, down to the one row that the database refuses. It reports that row and imports the rest.
- It prints its progress: each table that it reads, each chunk that it finishes (with the counts, and the time for the lookup and the write), and each table that ends. Each line starts with the time since the run began. When the database refuses a row, a line says so. The lines have counts, and never the values of a row. The report at the end says which rows failed.

```
[    1.2s] Reading Booking from the old database
[    1.9s]   read 2500 rows of Booking in 655ms
[    1.9s] bookings: 2500 rows to import
[    2.2s]   bookings: 1000 of 2500 (40%), 998 created, 0 updated, 0 skipped, 2 failed; looked up in 14ms, written in 210ms
```

- A row that is the same in both databases is skipped. A row that differs is updated. A row that is not in the new database is created. Nothing is made twice.
- Dates and times in the old database are UTC. They stay UTC. The time zone of the machine changes nothing.

## The report

At the end, the report has one line for each entity:

```
Entity                    fetched  created  updated  skipped   failed
bookings                        6        4        0        0        2
```

- **fetched**: rows read from the old database.
- **created**: rows added to the new database. In a dry run: rows that a real run would add.
- **updated**: rows that were in the new database and differed from the old row.
- **skipped**: rows that were already the same. Also rows that the importer does not carry over, see below.
- **failed**: rows that were not imported.

After the table come the notes. A note says what the importer decided for a row, with a count and up to three example IDs. After the notes comes every failed row, with the entity, the old ID and the reason.

The reasons never contain the values of the row, such as names or phone numbers.

### Rows with no parent

The old database had no foreign keys. Old data can point at rows that do not exist. The new schema has foreign keys. So the importer checks every reference.

- A row whose **required** parent is missing fails. The reason says which parent. Examples: a booking with no facility, a team with no organization.
- A **reference that may be empty** becomes empty, and the importer writes a note. Examples: the team of a member, the person who cancelled a booking.
- A row whose parent failed to import fails too: `its facility 0000... was not imported`.

## What goes where

| Old table | New table | Notes |
| --- | --- | --- |
| `UserAccount` | `accounts` | |
| `Tenant` | `tenants` | `RequireApproval` is `requires_approval`. `LegacyClaimEnabled` is `is_claiming_enabled`. `updated_at` is `created_at`. |
| `Unit` | `teams` | `created_at` is the creation time of the organization. The old table had none. |
| `TenantMember` | `members` | `UserId` is `account_id`. `updated_at` is `created_at`. |
| `Facility` | `facilities` | `Group` is `category`. `created_at` is the creation time of the organization. |
| `FacilityUnitAccess` | `facility_teams` | Rows with a missing facility or team fail. |
| `Booking` | `bookings` | `Conduct` is `title`, and a title longer than 100 characters is cut to 100 (the report says how many). `PocName` and `PocPhone` are `contact_name` and `contact_phone`. `StartUtc` and `EndUtc` are `starts_at` and `ends_at`. |
| `BookingCalendarEvent` | `booking_calendar_events` | |
| `CalendarConnection` | `calendar_connections` | One for each organization. |
| `TenantInvite` | `invites` | |
| `MemberClaimToken` | `member_claim_tokens` | |
| `TelegramLink` | `telegram_links` and `telegram_link_tokens` | A row with a chat becomes a link. A row with a token becomes a token. A row can be both. |
| `RosterEntry` | `roster_entries` | `Unit` is `team_name`. |
| `LoginOtp` | `login_codes` | One for each phone. If a phone has more than one, the newest wins. |
| `OutboxMessage` | `outbox_messages` | See below. |
| `AuditEntry` | `audit_entries` | `At` is `occurred_at`. |

The old numbers for statuses and roles become names (`Admin`, `Pending`, `Suspended`, ...). A number that the old system never used fails the row.

### Judgment calls

- **A link with no time.** If `TelegramLink.LinkedAt` is empty, the importer uses the time the account was made.
- **Short-lived rows.** Login codes and Telegram link tokens last minutes. The importer copies them anyway, including expired ones. This keeps every run the same, whatever the time of the run. The API ignores an expired row and removes it later.
- **Empty Telegram rows.** A `TelegramLink` row with no chat and no token has nothing to carry over. The importer notes it.
- **A target that is not an ID.** If `AuditEntry.TargetId` is not an ID, it becomes empty, with a note.

### The outbox

The outbox holds work that the system has not done yet: Telegram messages and calendar updates.

- The importer copies messages that are **not done** (`Pending`). They go out from the new system after the switch.
- It does not copy history: messages that are done, given up on or skipped. The notes say how many there are. One exception: if an earlier run copied a message while it was pending, and the old system has done it since, the next run updates the message. So it is not sent twice.
- A lease that the old system held is dropped. The attempt count and the time of the next attempt stay.
- The payload of a message has the old property names (`BookingIds`, `ActorMemberId`, `PreviousStartUtc`, ...). The importer reads them and writes the payload with the payload classes of the new code (`TelegramBookingPayload`, `CalendarBookingPayload`), so the handlers can read it. A message of a type that the importer does not know keeps its payload as it was, with a note.

## Exit codes

| Code | Meaning |
| --- | --- |
| 0 | Every row was imported, skipped as unchanged, or left out on purpose. |
| 2 | Some rows failed. The rest were imported. |
| 1 | The run stopped: the schema is missing, a database cannot be reached, a table of the old database cannot be read, or the old database said it started a read-only transaction and did not. |
| 64 | The arguments are wrong: no source, a connection string that cannot be read, or the same database twice. |

## What is not carried over

- The surrogate IDs of `CalendarConnection`, `FacilityUnitAccess`, `LoginOtp` and `TelegramLink`. The new tables use the owner's ID as the key. The old IDs held no other information.
- `TenantId` of `BookingCalendarEvent` and `FacilityUnitAccess`. It follows from the booking or the facility.
- Outbox history. See above.
- Rows that failed. Fix them in the old database and run the importer again.
- Nothing is changed in the hashes of tokens and codes: they are copied as they are.

## Tests

The tests make a database from `testResources/reference-schema.sql` (the old schema) on a test TiDB, fill it with every kind of row, including rows that point at nothing, and run the importer on a freshly migrated database.

```sh
BOOKASPACE_TEST_DB_URL=jdbc:mysql://127.0.0.1:4000 ./kotlin test -m importer
```
