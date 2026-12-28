package app.bookaspace.importer

import kotlin.system.exitProcess

/**
 * `bookaspace-import`: copies a database of the .NET version of BookASpace into a database that has the new schema. The old database is only read.
 * The exit code is 0 (everything imported), 2 (some rows could not be, the rest were), 1 (stopped by an error) or 64 (the arguments are wrong).
 */
fun main(args: Array<String>): Unit = exitProcess(ImportCommand.run(args.toList(), System.getenv(), ::println) { System.err.println(it) })
