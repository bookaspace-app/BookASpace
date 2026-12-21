# BookASpace.Importer

Copies a database of the old schema into a database of the new schema, with the same IDs. It only ever reads the old one.

## Run it

Make the new database and apply its schema first (`dotnet BookASpace.DbMigrator.dll apply --create-database`). Then:

```powershell
$env:ConnectionStrings__db = "Server=<host>;Port=4000;User ID=<user>;Password=<password>;Database=bookaspace";        # the new database
$env:Import__Source = "Server=<host>;Port=4000;User ID=<read only user>;Password=<password>;Database=bookaspace_old"; # the old database
dotnet run --project ./BookASpace.Importer -- --dry-run;   # reads, maps and compares, and writes nothing
dotnet run --project ./BookASpace.Importer;                # the import
```

`--source "<connection string>"` can be used in place of `Import__Source`. Prefer the variable: other users of the machine can see arguments.
The connection strings are never printed. In a container: `docker compose --profile import run --rm importer`.

The importer stops, with code 64, if the two databases are the same one, and with code 1 if the new database has not been migrated or the
source is not the old BookASpace database.

## What it does

- It copies the tables in the order that rows can refer to each other: accounts, organizations, teams, members, facilities (with the teams that
  may book them), bookings, calendar connections and events, invites, claim tokens, Telegram links and tokens, the roster, login codes, outbox
  messages and the audit trail.
- IDs, and the times the rows had, are kept. A time that the old database did not have is the time of the row it belongs to.
- The numbers that the old schema stored for enums become the names: `NotificationScope` 1, which the old system called Unit, is `Team`.
- A `TelegramLink` row becomes a link when it has a chat, and a link token when it has a token. A row with neither is not carried over.
- Of the login codes it takes the newest for each phone number.
- Only outbox messages that are still pending are carried over, with their payload in the shape the handlers read (the change as a name,
  times in UTC). A lease the old system held is dropped. Messages that are done or given up on are history. A message that an earlier run carried over while it
  was pending, and that is done now, is brought up to date, so it is not sent twice.
- Old audit entries with an action that starts with `unit.` start with `team.`.
- A booking title longer than the 100 characters the API allows is cut to fit.
- A row whose required parent is not there (a booking for a facility that was deleted) is left out and listed as failed. An optional
  reference to something that is not there (a member whose team is gone) is set to none, and counted in the notes. The old schema had no
  foreign keys, so a real database has some of both.

It can run any number of times. A row that is the same is skipped, one that changed is updated, one that is new is added. Rows are written in
chunks of 1000, each in one transaction. When the database refuses a row, the chunk is tried again in halves, until the one row is found and
reported. The report says why without the values, as it is read by more people than the database.

## The report

```
Table                      fetched  created  updated  skipped   failed
accounts                         5        5        0        0        0
...
Notes:
  - Booking.UnitId: its team is not in the old database, set to none: 1 (for example <id>)
Failed rows:
  - bookings <id>: its member <id> is not in the old database
```

The exit code is 0 when every row was imported, 2 when some rows failed (the rest was imported), 1 when the run stopped, and 64 when the
connection strings are missing or wrong.

## Notes

- The old database is read in one read-only transaction at repeatable read, so every table is read as it was when the run began. TiDB
  accepts a read-only transaction but does not enforce it, so the report says so. Use a login that can only read.
- The importer uses the entities of `BookASpace.WebApi` to write, so what it writes is what the API reads. `updated_at` is copied, not set to now.
- A run does not change what is in the new database that is not in the old one, and it overwrites what the old database has for a row it
  imported before. Stop the old system before the last run, and do not let the new one write until then.
