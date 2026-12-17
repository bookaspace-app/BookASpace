package app.bookaspace.fbs.data.entities

import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import app.bookaspace.fbs.data.instant
import app.bookaspace.fbs.data.uuidText

/** The code last sent to sign in with a phone number. Goes away with signing in by phone number. */
data class LoginOtp(
    val id: UUID,
    /** In E.164 form. */
    val phone: String,
    /** A hash of the code, so the code itself is never kept. */
    val codeHash: String,
    val createdAt: Instant = Instant.now(),
)

object LoginOtps : Table("LoginOtp") {
    val id = uuidText("Id")
    val phone = varchar("Phone", 32)
    val codeHash = varchar("CodeHash", 256)
    val createdAt = instant("CreatedAt")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("UX_LoginOtp_Phone", phone)
    }

    /** Writes every column of [e]: for `insert { it.from(e) }` and `update({ ... }) { it.from(e) }`. */
    fun UpdateBuilder<*>.from(e: LoginOtp) {
        this[LoginOtps.id] = e.id
        this[LoginOtps.phone] = e.phone
        this[LoginOtps.codeHash] = e.codeHash
        this[LoginOtps.createdAt] = e.createdAt
    }

    fun insert(e: LoginOtp) = insert { it.from(e) }
}

fun ResultRow.toLoginOtp() =
    LoginOtp(
        id = this[LoginOtps.id],
        phone = this[LoginOtps.phone],
        codeHash = this[LoginOtps.codeHash],
        createdAt = this[LoginOtps.createdAt],
    )
