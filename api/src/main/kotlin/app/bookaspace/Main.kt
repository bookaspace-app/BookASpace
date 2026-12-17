package app.bookaspace

import app.bookaspace.app.BookASpaceApp
import app.bookaspace.config.Configuration
import kotlinx.coroutines.runBlocking

/**
 * Runs the API: the configuration is the environment's (`ConnectionStrings__db`, `Telegram__Token`, ...), and it serves until it is stopped
 * (a SIGTERM stops it gracefully).
 */
fun main() {
    val app = runBlocking { BookASpaceApp.start(Configuration.load()) }
    Runtime.getRuntime().addShutdownHook(Thread({ app.close() }, "bookaspace-shutdown"))
    Thread.currentThread().join()
}
