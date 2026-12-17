package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID

/** The code last sent to sign in with a phone number. Goes away with signing in by phone number. */
data class LoginOtp(
    val id: UUID,
    /** In E.164 form. */
    val phone: String,
    /** A hash of the code, so the code itself is never kept. */
    val codeHash: String,
    val createdAt: Instant = Instant.now(),
)
