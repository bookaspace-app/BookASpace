# Offboarding: deleting an organization, and erasing what is asked to be erased

An admin can delete their organization, and it is deleted for good some days later. See
[ADR 0001](../adr/0001-clerk-multitenancy-tidb.md) for why it is in two steps.

## What happens

1. An admin asks (`POST /tenants/{slug}/deletion`, from the settings page), typing the address of the organization. It becomes
   **pending deletion**: nobody in it can use it, its invite links stop working, and nothing is deleted. The people in it are told, and any
   admin of it can restore it. It is written in its history.
2. `Limits__DeletionGraceDays` (30) days later it is **due**. Nothing happens by itself: `purge-tenants` deletes the ones that are due, and
   everything of them (bookings, people, facilities, teams, links, the history, the outbox, the calendar connection). Accounts stay, and
   so do the chats people connected, which are theirs. What was copied to somebody's Google Calendar stays there: it is theirs.
3. Until it has been purged, an admin can still restore it, even after it was due.

## Run the purge on a schedule

Once a day is enough. On Coolify, a scheduled task in the API's container, or the migrator's:

```bash
dotnet BookASpace.DbMigrator.dll purge-tenants
```

It logs what it deleted, by organization and by kind, and "No organization is due to be deleted." when there is none. It is safe to run twice, or
at the same time as somebody restoring: an organization is locked and looked at again before it is deleted, so one that was just restored stays.

To see what it would do first:

```bash
dotnet BookASpace.DbMigrator.dll purge-tenants --dry-run
```

## Somebody has to be erased sooner

For a request to have an organization's data erased before the days are up (a request under the PDPA, say):

1. Have an admin of the organization ask for it to be deleted in the app. Nothing is deleted for an organization that hasn't been asked to be.
2. `dotnet BookASpace.DbMigrator.dll purge-tenants --tenant <slug> --dry-run`, to see what will go.
3. `dotnet BookASpace.DbMigrator.dll purge-tenants --tenant <slug> --early`.

It exits with 1 if there is no such organization, or it isn't to be deleted, or (without `--early`) it isn't due yet.

There is no purge of one person apart from their Clerk account being deleted, which erases their name, email and chat but keeps the bookings they
made as a former member's (see the README).

## Things to know

- The address is free to be used again once it is purged, by anybody. Nobody from before is in the new organization.
- The purge is a deletion of rows by the organization's ID, in one transaction for each organization. If a new table with a `TenantId` is
  added and left out of `TenantPurges.TenantOwned`, a test fails.
- Nothing is kept of a purged organization but the log lines. Take a backup first if it may be wanted again: there is no undoing it.
- To stop an organization being used without deleting it, suspend it instead (`suspend --tenant <slug>`, see the README).
