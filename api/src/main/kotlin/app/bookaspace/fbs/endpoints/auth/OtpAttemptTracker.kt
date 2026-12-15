package app.bookaspace.fbs.endpoints.auth

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Limits how many times each login code can be tried, so a six digit code can't be guessed.
 *
 * Attempts are counted in memory, per phone number and code (identified by its stored hash, which
 * is different for every code that is sent). Asking for a new code starts a new count. The count is lost when the app restarts, which only gives a guesser a fresh few tries at
 * a code that also expires after [LIFETIME].
 */
class OtpAttemptTracker {
    private class Entry(val codeHash: String, val attempts: Int)

    private val attempts = ConcurrentHashMap<String, Entry>()

    /**
     * Counts an attempt at the code with the stored hash [codeHash] before it is
     * checked, so parallel guesses can't all slip past the limit.
     *
     * @return False once the code has been tried [MAX_ATTEMPTS] times.
     */
    fun tryStartAttempt(phone: String, codeHash: String): Boolean {
        val entry = attempts.compute(phone) { _, current ->
            if (current != null && current.codeHash == codeHash) Entry(codeHash, current.attempts + 1) else Entry(codeHash, 1)
        }!!

        return entry.attempts <= MAX_ATTEMPTS
    }

    /** Forgets the attempts once a code has been used. */
    fun reset(phone: String) {
        attempts.remove(phone)
    }

    companion object {
        /** How long a code can be used for after it was sent. */
        val LIFETIME: Duration = Duration.ofMinutes(5)

        const val MAX_ATTEMPTS = 5
    }
}
