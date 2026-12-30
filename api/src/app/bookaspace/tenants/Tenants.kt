package app.bookaspace.tenants

import app.bookaspace.accounts.AccountRepository
import app.bookaspace.accounts.Accounts
import app.bookaspace.data.Database
import app.bookaspace.audit.AuditEntries
import app.bookaspace.bookings.BookingCalendarEvents
import app.bookaspace.bookings.Bookings
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import app.bookaspace.facilities.Facilities
import app.bookaspace.facilities.FacilityTeams
import app.bookaspace.legacy.RosterEntries
import app.bookaspace.members.Invites
import app.bookaspace.members.MemberClaimTokens
import app.bookaspace.members.Members
import app.bookaspace.outbox.OutboxMessages
import io.ktor.openapi.JsonSchema
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** An organisation, which owns everything else. The `tenants` table. */
object Tenants : UUIDTable("tenants") {
    /** In the address, so it is compared exactly as written (`utf8mb4_bin`). */
    val slug = varchar("slug", 63, collate = "utf8mb4_bin").uniqueIndex("ux_tenants_slug")
    val name = varchar("name", 200)
    val timeZone = varchar("time_zone", 64).default("Asia/Singapore")
    val defaultCountryCode = varchar("default_country_code", 4).default("65")
    val slotMinutes = integer("slot_minutes").default(30)
    val status = enumerationByName<TenantStatus>("status", 16).default(TenantStatus.Active)
    val deleteAfter = timestamp("delete_after").nullable()
    val requiresApproval = bool("requires_approval").default(true)
    val isClaimingEnabled = bool("is_claiming_enabled").default(false)
    val createdByAccountId = optReference("created_by_account_id", Accounts, onDelete = ReferenceOption.SET_NULL)
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
}

/** Groups of people in an organisation, that members and bookings belong to. The `teams` table. */
object Teams : UUIDTable("teams") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)
    val name = varchar("name", 100)
    val createdAt = timestamp("created_at")

    init {
        uniqueIndex("ux_teams_tenant_name", tenantId, name)
    }
}

/** The Google calendar an organisation's bookings are copied to; at most one. The `calendar_connections` table. */
object CalendarConnections : Table("calendar_connections") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)
    val calendarId = varchar("calendar_id", 256)
    val status = enumerationByName<CalendarConnectionStatus>("status", 16).default(CalendarConnectionStatus.Active)
    val lastError = varchar("last_error", 1000).nullable()
    val verificationCodeHash = varchar("verification_code_hash", 64).nullable()
    val verificationExpiresAt = timestamp("verification_expires_at").nullable()
    val createdAt = timestamp("created_at")

    override val primaryKey = PrimaryKey(tenantId)
}

@Serializable
@JsonSchema.Title("TenantStatus")
enum class TenantStatus {
    Active,
    Suspended,
    PendingDeletion,
}

@Serializable
enum class CalendarConnectionStatus {
    Active,
    Failed,
    Disabled,
    Pending,
}

data class Tenant(
    val id: UUID,
    val slug: String,
    val name: String,
    val timeZone: String = "Asia/Singapore",
    val defaultCountryCode: String = "65",
    val slotMinutes: Int = 30,
    val status: TenantStatus = TenantStatus.Active,
    /** When an organisation that is to be deleted is deleted for good. */
    val deleteAfter: Instant? = null,
    /** Whether people who join with an invite wait to be approved. */
    val requiresApproval: Boolean = true,
    /** Whether people on the roster can claim their place by phone number. */
    val isClaimingEnabled: Boolean = false,
    val createdByAccountId: UUID? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = createdAt,
) {
    val isActive: Boolean get() = status == TenantStatus.Active
}

data class Team(val id: UUID, val tenantId: UUID, val name: String, val createdAt: Instant = Instant.now())

data class CalendarConnection(
    val tenantId: UUID,
    val calendarId: String,
    val status: CalendarConnectionStatus = CalendarConnectionStatus.Active,
    val lastError: String? = null,
    val verificationCodeHash: String? = null,
    val verificationExpiresAt: Instant? = null,
    val createdAt: Instant = Instant.now(),
)

/** The tenants package: organisations, their teams and calendar connection. Aggregate root: [Tenant]. */
class TenantRepository(private val db: Database) {
    suspend fun find(id: UUID): Tenant? = db.transaction { Tenants.selectAll().where { Tenants.id eq id }.firstOrNull()?.toTenant() }

    suspend fun findBySlug(slug: String): Tenant? = db.transaction { Tenants.selectAll().where { Tenants.slug eq slug }.firstOrNull()?.toTenant() }

    suspend fun findAll(ids: Collection<UUID>): List<Tenant> =
        db.transaction { if (ids.isEmpty()) emptyList() else Tenants.selectAll().where { Tenants.id inList ids.toSet() }.map { it.toTenant() } }

    suspend fun all(): List<Tenant> = db.transaction { Tenants.selectAll().orderBy(Tenants.createdAt).map { it.toTenant() } }

    /** Adds one. A slug that is taken is refused with a duplicate-key error (see `isDuplicate`). */
    suspend fun insert(tenant: Tenant) {
        db.transaction { Tenants.insert { it.write(tenant) } }
    }

    /** Adds the organisation, or changes the one with its ID. */
    suspend fun save(tenant: Tenant) {
        db.transaction { Tenants.saveWhere({ Tenants.id eq tenant.id }) { it.write(tenant) } }
    }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertAll(tenants: List<Tenant>) {
        db.transaction { Tenants.insertAll(tenants) { write(it) } }
    }

    /** Changes the name, time zone, calling code, slot length and the two ways people get in, and nothing else, so that what changed at the same moment (its status) is kept. */
    suspend fun updateSettings(t: Tenant) {
        db.transaction {
            Tenants.update({ Tenants.id eq t.id }) {
                it[name] = t.name
                it[timeZone] = t.timeZone
                it[defaultCountryCode] = t.defaultCountryCode
                it[slotMinutes] = t.slotMinutes
                it[requiresApproval] = t.requiresApproval
                it[isClaimingEnabled] = t.isClaimingEnabled
                it[updatedAt] = t.updatedAt
            }
        }
    }

    /** Makes the organisation active, suspended or to be deleted [deleteAfter]. */
    suspend fun setStatus(id: UUID, status: TenantStatus, deleteAfter: Instant?, at: Instant) {
        db.transaction {
            Tenants.update({ Tenants.id eq id }) {
                it[Tenants.status] = status
                it[Tenants.deleteAfter] = deleteAfter
                it[updatedAt] = at
            }
        }
    }

    /** The addresses of the organisations that were asked to be deleted and whose time is up, the earliest first. */
    suspend fun dueForPurge(now: Instant): List<String> =
        db.transaction {
            Tenants.select(Tenants.slug)
                .where { (Tenants.status eq TenantStatus.PendingDeletion) and Tenants.deleteAfter.isNotNull() and (Tenants.deleteAfter lessEq now) }
                .orderBy(Tenants.deleteAfter)
                .map { it[Tenants.slug] }
        }

    /**
     * How many rows of each kind the organisation owns, by table name, the organisation itself included. The organisation is the root of everything it owns, which is why this
     * and [delete] are the one place that reaches into other aggregates' tables.
     */
    suspend fun ownedRowCounts(id: UUID): Map<String, Int> =
        db.transaction {
            linkedMapOf(
                "audit_entries" to AuditEntries.selectAll().where { AuditEntries.tenantId eq id }.count().toInt(),
                "booking_calendar_events" to BookingCalendarEvents.innerJoin(Bookings).selectAll().where { Bookings.tenantId eq id }.count().toInt(),
                "bookings" to Bookings.selectAll().where { Bookings.tenantId eq id }.count().toInt(),
                "calendar_connections" to CalendarConnections.selectAll().where { CalendarConnections.tenantId eq id }.count().toInt(),
                "facility_teams" to FacilityTeams.innerJoin(Facilities).selectAll().where { Facilities.tenantId eq id }.count().toInt(),
                "facilities" to Facilities.selectAll().where { Facilities.tenantId eq id }.count().toInt(),
                "member_claim_tokens" to MemberClaimTokens.selectAll().where { MemberClaimTokens.tenantId eq id }.count().toInt(),
                "outbox_messages" to OutboxMessages.selectAll().where { OutboxMessages.tenantId eq id }.count().toInt(),
                "roster_entries" to RosterEntries.selectAll().where { RosterEntries.tenantId eq id }.count().toInt(),
                "invites" to Invites.selectAll().where { Invites.tenantId eq id }.count().toInt(),
                "members" to Members.selectAll().where { Members.tenantId eq id }.count().toInt(),
                "teams" to Teams.selectAll().where { Teams.tenantId eq id }.count().toInt(),
                "tenants" to Tenants.selectAll().where { Tenants.id eq id }.count().toInt(),
            )
        }

    /**
     * Deletes the organisation and everything that is its own, in the transaction that is open. Every table that belongs to an organisation refers to it with
     * `ON DELETE CASCADE`, so deleting it takes them all, except bookings: they refer to facilities and members with `RESTRICT`, which a cascade does not get round
     * (the order it goes in is not defined), so they go first, taking their calendar events with them.
     */
    suspend fun delete(id: UUID) {
        db.transaction {
            Bookings.deleteWhere { Bookings.tenantId eq id }
            Tenants.deleteWhere { Tenants.id eq id }
        }
    }

    /**
     * How many organisations the account has made, by a locking read: a plain one in a transaction would see how things were when it began, and not what another
     * request has made since it took the account's lock (see [AccountRepository.lock]).
     */
    suspend fun countCreatedBy(accountId: UUID): Int =
        db.transaction { Tenants.select(Tenants.id).where { Tenants.createdByAccountId eq accountId }.forUpdate().toList().size }

    /** Holds the organisation's row until the transaction ends, found by the address as it is written. */
    suspend fun lockBySlug(slug: String): Tenant? = db.transaction { Tenants.selectAll().where { Tenants.slug eq slug }.forUpdate().firstOrNull()?.toTenant() }

    /** Holds the organisation's row until the transaction ends, so what must not happen twice at once (a limit) is decided one at a time. */
    suspend fun lock(id: UUID): Tenant? = db.transaction { Tenants.selectAll().where { Tenants.id eq id }.forUpdate().firstOrNull()?.toTenant() }

    suspend fun countByStatus(): Map<TenantStatus, Long> = db.transaction {
        val count = Tenants.id.count()
        Tenants.select(Tenants.status, count).groupBy(Tenants.status).associate { it[Tenants.status] to it[count] }
    }

    suspend fun calendarConnectionCountByStatus(): Map<CalendarConnectionStatus, Long> = db.transaction {
        val count = CalendarConnections.tenantId.count()
        CalendarConnections.select(CalendarConnections.status, count).groupBy(CalendarConnections.status).associate { it[CalendarConnections.status] to it[count] }
    }

    suspend fun teamCount(tenantId: UUID): Long = db.transaction { Teams.select(Teams.id.count()).where { Teams.tenantId eq tenantId }.single()[Teams.id.count()] }

    suspend fun teams(tenantId: UUID): List<Team> =
        db.transaction { Teams.selectAll().where { Teams.tenantId eq tenantId }.orderBy(Teams.name to SortOrder.ASC).map { it.toTeam() } }

    suspend fun findTeam(tenantId: UUID, id: UUID): Team? =
        db.transaction { Teams.selectAll().where { (Teams.tenantId eq tenantId) and (Teams.id eq id) }.firstOrNull()?.toTeam() }

    /** Whether every one of [ids] is a team of the organisation. */
    suspend fun hasTeams(tenantId: UUID, ids: Collection<UUID>): Boolean =
        ids.isEmpty() ||
            db.transaction { Teams.select(Teams.id.count()).where { (Teams.tenantId eq tenantId) and (Teams.id inList ids) }.single()[Teams.id.count()] } == ids.toSet().size.toLong()

    /** The team, held until the transaction ends, so nobody can start to use it between looking and deleting. */
    suspend fun lockTeam(tenantId: UUID, id: UUID): Team? =
        db.transaction { Teams.selectAll().where { (Teams.tenantId eq tenantId) and (Teams.id eq id) }.forUpdate().firstOrNull()?.toTeam() }

    suspend fun insertTeam(team: Team) {
        db.transaction { Teams.insert { it.write(team) } }
    }

    suspend fun saveTeam(team: Team) {
        db.transaction { Teams.saveWhere({ Teams.id eq team.id }) { it.write(team) } }
    }

    /** Those that exist, in whichever organisation. */
    suspend fun findTeams(ids: Collection<UUID>): List<Team> =
        db.transaction { if (ids.isEmpty()) emptyList() else Teams.selectAll().where { Teams.id inList ids }.map { it.toTeam() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertTeams(teams: List<Team>) {
        db.transaction { Teams.insertAll(teams) { write(it) } }
    }

    /** Renames a team. False if there is no such team in the organisation. */
    suspend fun renameTeam(tenantId: UUID, id: UUID, name: String): Boolean =
        db.transaction { Teams.update({ (Teams.tenantId eq tenantId) and (Teams.id eq id) }) { it[Teams.name] = name } > 0 }

    /** Deletes it. What belonged to it is left without a team. False if there is no such team in the organisation. */
    suspend fun deleteTeam(tenantId: UUID, id: UUID): Boolean = db.transaction { Teams.deleteWhere { (Teams.tenantId eq tenantId) and (Teams.id eq id) } > 0 }

    suspend fun calendarConnection(tenantId: UUID): CalendarConnection? =
        db.transaction { CalendarConnections.selectAll().where { CalendarConnections.tenantId eq tenantId }.firstOrNull()?.toCalendarConnection() }

    /** The organisations whose calendar is working, or only [only] if it is one of them. */
    suspend fun tenantIdsWithActiveCalendar(only: UUID? = null): List<UUID> =
        db.transaction {
            CalendarConnections.select(CalendarConnections.tenantId)
                .where { (CalendarConnections.status eq CalendarConnectionStatus.Active) and (if (only == null) Op.TRUE else CalendarConnections.tenantId eq only) }
                .map { it[CalendarConnections.tenantId].value }
        }

    /** Whether an organisation other than [tenantId] has the calendar. */
    suspend fun isCalendarTakenByAnother(calendarId: String, tenantId: UUID): Boolean =
        db.transaction {
            !CalendarConnections.select(CalendarConnections.tenantId)
                .where { (CalendarConnections.calendarId eq calendarId) and (CalendarConnections.tenantId neq tenantId) }
                .limit(1)
                .empty()
        }

    /**
     * Asks to connect [connection], which is waiting for its code: adds it, or changes one that is not working. False if the organisation's calendar is working.
     * Two requests that both find none add it at the same time, and the second is refused with a duplicate-key error (see `isDuplicate`).
     */
    suspend fun startCalendarConnection(connection: CalendarConnection): Boolean =
        db.transaction {
            val exists = !CalendarConnections.select(CalendarConnections.tenantId).where { CalendarConnections.tenantId eq connection.tenantId }.empty()
            if (!exists) {
                CalendarConnections.insert { it.write(connection) }
                return@transaction true
            }

            CalendarConnections.update({ (CalendarConnections.tenantId eq connection.tenantId) and (CalendarConnections.status neq CalendarConnectionStatus.Active) }) {
                it[calendarId] = connection.calendarId
                it[status] = CalendarConnectionStatus.Pending
                it[lastError] = null
                it[verificationCodeHash] = connection.verificationCodeHash
                it[verificationExpiresAt] = connection.verificationExpiresAt
            } > 0
        }

    /** Makes a connection that is waiting for [codeHash] work. False if it is not waiting for that. */
    suspend fun activateCalendarConnection(tenantId: UUID, codeHash: String): Boolean =
        db.transaction {
            CalendarConnections.update(
                {
                    (CalendarConnections.tenantId eq tenantId) and (CalendarConnections.status eq CalendarConnectionStatus.Pending) and
                        (CalendarConnections.verificationCodeHash eq codeHash)
                },
            ) {
                it[status] = CalendarConnectionStatus.Active
                it[lastError] = null
                it[verificationCodeHash] = null
                it[verificationExpiresAt] = null
            } > 0
        }

    /** Stops sending to a calendar that works, and says why. False if it was not working already, so only one of several that find it out is the one that says so. */
    suspend fun failCalendarConnection(tenantId: UUID, error: String): Boolean =
        db.transaction {
            CalendarConnections.update({ (CalendarConnections.tenantId eq tenantId) and (CalendarConnections.status eq CalendarConnectionStatus.Active) }) {
                it[status] = CalendarConnectionStatus.Failed
                it[lastError] = error
            } > 0
        }

    suspend fun saveCalendarConnection(connection: CalendarConnection) {
        db.transaction { CalendarConnections.saveWhere({ CalendarConnections.tenantId eq connection.tenantId }) { it.write(connection) } }
    }

    suspend fun calendarConnections(tenantIds: Collection<UUID>): List<CalendarConnection> =
        db.transaction { if (tenantIds.isEmpty()) emptyList() else CalendarConnections.selectAll().where { CalendarConnections.tenantId inList tenantIds }.map { it.toCalendarConnection() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertCalendarConnections(connections: List<CalendarConnection>) {
        db.transaction { CalendarConnections.insertAll(connections) { write(it) } }
    }

    suspend fun deleteCalendarConnection(tenantId: UUID) {
        db.transaction { CalendarConnections.deleteWhere { CalendarConnections.tenantId eq tenantId } }
    }

    private fun UpdateBuilder<*>.write(t: Tenant) {
        this[Tenants.id] = t.id
        this[Tenants.slug] = t.slug
        this[Tenants.name] = t.name
        this[Tenants.timeZone] = t.timeZone
        this[Tenants.defaultCountryCode] = t.defaultCountryCode
        this[Tenants.slotMinutes] = t.slotMinutes
        this[Tenants.status] = t.status
        this[Tenants.deleteAfter] = t.deleteAfter
        this[Tenants.requiresApproval] = t.requiresApproval
        this[Tenants.isClaimingEnabled] = t.isClaimingEnabled
        this[Tenants.createdByAccountId] = t.createdByAccountId
        this[Tenants.createdAt] = t.createdAt
        this[Tenants.updatedAt] = t.updatedAt
    }

    private fun UpdateBuilder<*>.write(t: Team) {
        this[Teams.id] = t.id
        this[Teams.tenantId] = t.tenantId
        this[Teams.name] = t.name
        this[Teams.createdAt] = t.createdAt
    }

    private fun UpdateBuilder<*>.write(c: CalendarConnection) {
        this[CalendarConnections.tenantId] = c.tenantId
        this[CalendarConnections.calendarId] = c.calendarId
        this[CalendarConnections.status] = c.status
        this[CalendarConnections.lastError] = c.lastError
        this[CalendarConnections.verificationCodeHash] = c.verificationCodeHash
        this[CalendarConnections.verificationExpiresAt] = c.verificationExpiresAt
        this[CalendarConnections.createdAt] = c.createdAt
    }

    private fun ResultRow.toTenant() =
        Tenant(
            this[Tenants.id].value, this[Tenants.slug], this[Tenants.name], this[Tenants.timeZone], this[Tenants.defaultCountryCode], this[Tenants.slotMinutes],
            this[Tenants.status], this[Tenants.deleteAfter], this[Tenants.requiresApproval], this[Tenants.isClaimingEnabled], this[Tenants.createdByAccountId]?.value,
            this[Tenants.createdAt], this[Tenants.updatedAt],
        )

    private fun ResultRow.toTeam() = Team(this[Teams.id].value, this[Teams.tenantId].value, this[Teams.name], this[Teams.createdAt])

    private fun ResultRow.toCalendarConnection() =
        CalendarConnection(
            this[CalendarConnections.tenantId].value, this[CalendarConnections.calendarId], this[CalendarConnections.status], this[CalendarConnections.lastError],
            this[CalendarConnections.verificationCodeHash], this[CalendarConnections.verificationExpiresAt], this[CalendarConnections.createdAt],
        )
}
