package app.bookaspace.migrator

/**
 * The database migrator's entry point: `diff`, `apply`, `promote-admin`, `suspend`, `unsuspend`, `list-tenants` and
 * `purge-tenants`, see [Cli]. The database is the one in `DATABASE_URL`, `DATABASE_USER` and `DATABASE_PASSWORD`. The exit code is the command's, and 1 for a failure.
 *
 * In the container: `java -jar /app/migrator.jar apply --create-database`.
 */
fun main(args: Array<String>) = Cli.run(args.toList())
