package app.bookaspace.fbs

import app.bookaspace.fbs.app.FbsApp
import app.bookaspace.fbs.config.Configuration
import kotlinx.coroutines.runBlocking

/**
 * Runs the API: the configuration is the environment's (`ConnectionStrings__db`, `Telegram__Token`, ...), and it serves until it is stopped
 * (a SIGTERM stops it gracefully).
 */
fun main() {
    val app = runBlocking { FbsApp.start(Configuration.load()) }
    Runtime.getRuntime().addShutdownHook(Thread({ app.close() }, "fbs-shutdown"))
    Thread.currentThread().join()
}
