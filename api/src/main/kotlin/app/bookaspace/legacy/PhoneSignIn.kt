package app.bookaspace.legacy

import app.bookaspace.data.Database
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.data.saveWhere
import app.bookaspace.tenants.Tenants
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.bouncycastle.crypto.generators.SCrypt
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll

// Everything for signing in by phone number, from before Clerk. This package can be deleted with that feature.

/** The code sent to a phone to sign in; one for each number. The `login_codes` table. */
object LoginCodes : Table("login_codes") {
    val phone = varchar("phone", 32)
    val codeHash = varchar("code_hash", 256)
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(phone)
}

/** People an organisation expects, with their phone numbers, to be matched when they sign in. The `roster_entries` table. */
object RosterEntries : UUIDTable("roster_entries") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)
    val name = varchar("name", 200)
    val teamName = varchar("team_name", 100).nullable()
    val phone = varchar("phone", 32)

    init {
        uniqueIndex("ux_roster_entries_tenant_phone", tenantId, phone)
    }
}

/** A code sent to [phone] (as stored, `+6591234567`), kept as a hash made the way Node's `scryptSync(code, phone, 64)` makes it. */
data class LoginCode(val phone: String, val codeHash: String, val createdAt: Instant = Instant.now()) {
    /** A code is good for [LIFETIME] after it was sent. */
    fun isExpired(at: Instant): Boolean = createdAt.plus(LIFETIME) < at

    /** A new code can only be asked for when the last was sent more than a minute ago. */
    fun canBeReplaced(at: Instant): Boolean = createdAt.plus(REISSUE_AFTER) <= at

    @OptIn(ExperimentalStdlibApi::class)
    fun matches(code: String): Boolean = MessageDigest.isEqual(codeHash.hexToByteArray(), hash(code, phone).hexToByteArray())

    companion object {
        val LIFETIME: Duration = Duration.ofMinutes(5)
        private val REISSUE_AFTER: Duration = Duration.ofSeconds(60)

        @OptIn(ExperimentalStdlibApi::class)
        private fun hash(code: String, phone: String): String =
            SCrypt.generate(code.toByteArray(), PhoneNumbers.toApi(phone)!!.toByteArray(), 16384, 8, 1, 64).toHexString(HexFormat { upperCase = true })

        fun issue(code: String, phone: String, at: Instant) = LoginCode(phone, hash(code, phone), at)
    }
}

data class RosterEntry(val id: UUID, val tenantId: UUID, val name: String, val teamName: String? = null, val phone: String)

class PhoneSignInRepository(private val db: Database) {
    suspend fun findLoginCode(phone: String): LoginCode? =
        db.transaction { LoginCodes.selectAll().where { LoginCodes.phone eq phone }.firstOrNull()?.let { LoginCode(it[LoginCodes.phone], it[LoginCodes.codeHash], it[LoginCodes.createdAt]) } }

    /** Makes this the number's code, replacing the last. */
    suspend fun saveLoginCode(code: LoginCode) {
        db.transaction {
            LoginCodes.saveWhere({ LoginCodes.phone eq code.phone }) {
                it[LoginCodes.phone] = code.phone
                it[LoginCodes.codeHash] = code.codeHash
                it[LoginCodes.createdAt] = code.createdAt
            }
        }
    }

    suspend fun deleteLoginCode(phone: String) {
        db.transaction { LoginCodes.deleteWhere { LoginCodes.phone eq phone } }
    }

    suspend fun loginCodeCount(): Long = db.transaction { LoginCodes.selectAll().count() }

    suspend fun deleteLoginCodesBefore(before: Instant): Int = db.transaction { LoginCodes.deleteWhere { createdAt less before } }

    suspend fun roster(tenantId: UUID): List<RosterEntry> =
        db.transaction { RosterEntries.selectAll().where { RosterEntries.tenantId eq tenantId }.orderBy(RosterEntries.name to SortOrder.ASC).map { it.toEntry() } }

    suspend fun findRosterEntry(id: UUID): RosterEntry? = db.transaction { RosterEntries.selectAll().where { RosterEntries.id eq id }.firstOrNull()?.toEntry() }

    suspend fun findRosterEntry(tenantId: UUID, phone: String): RosterEntry? =
        db.transaction { RosterEntries.selectAll().where { (RosterEntries.tenantId eq tenantId) and (RosterEntries.phone eq phone) }.firstOrNull()?.toEntry() }

    suspend fun saveRosterEntry(entry: RosterEntry) {
        db.transaction {
            RosterEntries.saveWhere({ RosterEntries.id eq entry.id }) {
                it[RosterEntries.id] = entry.id
                it[RosterEntries.tenantId] = entry.tenantId
                it[RosterEntries.name] = entry.name
                it[RosterEntries.teamName] = entry.teamName
                it[RosterEntries.phone] = entry.phone
            }
        }
    }

    suspend fun deleteRoster(tenantId: UUID) {
        db.transaction { RosterEntries.deleteWhere { RosterEntries.tenantId eq tenantId } }
    }

    private fun ResultRow.toEntry() = RosterEntry(this[RosterEntries.id].value, this[RosterEntries.tenantId].value, this[RosterEntries.name], this[RosterEntries.teamName], this[RosterEntries.phone])
}
