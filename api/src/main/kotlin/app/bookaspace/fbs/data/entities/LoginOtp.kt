package app.bookaspace.fbs.data.entities

import app.bookaspace.fbs.data.Row
import app.bookaspace.fbs.data.Table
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

object LoginOtps : Table<LoginOtp>("LoginOtp") {
    val id = uuid("Id", LoginOtp::id).primaryKey()
    val phone = string("Phone", 32, LoginOtp::phone)
    val codeHash = string("CodeHash", 256, LoginOtp::codeHash)
    val createdAt = instant("CreatedAt", get = LoginOtp::createdAt)

    init {
        uniqueIndex("UX_LoginOtp_Phone", phone)
    }

    override fun read(row: Row) = LoginOtp(id = row[id], phone = row[phone], codeHash = row[codeHash], createdAt = row[createdAt])
}
