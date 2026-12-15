package app.bookaspace.fbs.notifications

import app.bookaspace.fbs.config.Configuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the messages sent to Telegram, all of them together, under what it allows a bot, which is about
 * 30 a second, so telling 50 people about a batch of bookings can't get the bot told to stop.
 *
 * A token bucket as the C# `TokenBucketRateLimiter` was: a full bucket to begin with, which is filled up again by the whole limit once a second,
 * and those waiting for a token are given one in the order they asked.
 */
class TelegramThrottle(config: Configuration) {
    private val perSecond = maxOf(1, config.getInt("Telegram:MessagesPerSecond", 25))
    private val period = 1_000_000_000L

    // Waiting for the mutex is waiting in line, and it is first come first served
    private val line = Mutex()
    private var tokens = perSecond
    private var lastReplenished = System.nanoTime()

    /** Waits until a message can be sent. */
    suspend fun await() {
        line.withLock {
            while (true) {
                val now = System.nanoTime()
                val periods = (now - lastReplenished) / period
                if (periods > 0) {
                    lastReplenished += periods * period
                    tokens = minOf(perSecond.toLong(), tokens + periods * perSecond).toInt()
                }

                if (tokens > 0) {
                    tokens--
                    return
                }

                delay(((lastReplenished + period - now) / 1_000_000L).coerceAtLeast(1))
            }
        }
    }
}
