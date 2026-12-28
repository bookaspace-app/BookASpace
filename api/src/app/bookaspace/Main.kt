package app.bookaspace

import app.bookaspace.app.BookASpaceApp
import io.ktor.server.config.ApplicationConfig
import kotlinx.coroutines.runBlocking

/**
 * Runs the API with the settings of `application.yaml`, which takes them from the environment (`DATABASE_URL`, `TELEGRAM_TOKEN`, ...), and serves until it is
 * stopped (a SIGTERM stops it gracefully).
 */
fun main() {
    val app = runBlocking { BookASpaceApp.start(ApplicationConfig(null)) }
    Runtime.getRuntime().addShutdownHook(Thread({ app.close() }, "bookaspace-shutdown"))
    Thread.currentThread().join()
}
