package app.bookaspace.fbs.migrator

/**
 * The database migrator's entry point: `diff`, `apply`, `promote-admin`, `suspend`, `unsuspend`, `list-tenants` and
 * `purge-tenants`, see [Cli]. The database is the one in `ConnectionStrings__db`. The exit code is the command's, and 1 for a failure.
 *
 * In the container: `/app/bin/migrator apply --create-database` (the start script of the Gradle distribution).
 */
fun main(args: Array<String>) = Cli.run(args.toList())
