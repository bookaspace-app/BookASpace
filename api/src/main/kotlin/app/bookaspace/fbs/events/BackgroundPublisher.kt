package app.bookaspace.fbs.events

import app.bookaspace.fbs.options.EventOptions
import app.bookaspace.fbs.slices.BackgroundJob
import kotlin.reflect.KClass
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/** Does the work for one kind of event (`IEventHandler<TEvent>`). */
fun interface EventHandler<E : Any> {
    suspend fun handle(event: E)
}

/**
 * Publishes events one at a time in the background, so requests don't wait for the Telegram
 * messages they trigger to be sent.
 *
 * The handlers of each kind of event are given when it is made. [job] is what runs it: the application starts it with the others and cancels it when it
 * stops, and what is queued by then is still published first, as the C# service did once the server had finished handling requests.
 */
class BackgroundPublisher(private val options: EventOptions, handlers: List<Pair<KClass<*>, EventHandler<*>>> = emptyList()) {
    private val log = LoggerFactory.getLogger(BackgroundPublisher::class.java)

    private val handlersByType: Map<KClass<*>, List<EventHandler<*>>> = handlers.groupBy({ it.first }, { it.second })

    private class Queued(val event: Any, val publish: suspend () -> Unit)

    private val queue = Channel<Queued>(Channel.UNLIMITED)

    fun <E : Any> publish(event: E) {
        if (!options.enabled) return

        val handlers = handlersByType[event::class].orEmpty()
        val sent = queue.trySend(
            Queued(event) {
                // Mode.WaitForAll: every handler is run, and the first to fail is thrown once all have finished
                var failure: Throwable? = null
                for (handler in handlers) {
                    @Suppress("UNCHECKED_CAST")
                    try {
                        (handler as EventHandler<Any>).handle(event)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (failure == null) failure = e else failure.addSuppressed(e)
                    }
                }

                failure?.let { throw it }
            },
        )
        if (sent.isFailure) log.error("Dropped {} as the app has stopped", event::class.simpleName)
    }

    /** What runs it. */
    fun job(): BackgroundJob =
        BackgroundJob("booking-events") {
            try {
                for (item in queue) publishOne(item)
            } finally {
                // Nothing more can be queued once the application is stopping: publish what already is
                queue.close()
                withContext(NonCancellable) {
                    while (true) publishOne(queue.tryReceive().getOrNull() ?: break)
                }
            }
        }

    private suspend fun publishOne(item: Queued) {
        try {
            item.publish()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.error("Failed to publish {}", item.event::class.simpleName, e)
        }
    }
}
