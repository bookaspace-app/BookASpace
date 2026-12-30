package app.bookaspace.facilities

import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import app.bookaspace.tenants.Teams
import app.bookaspace.tenants.Tenants
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Something that can be booked. The `facilities` table. */
object Facilities : UUIDTable("facilities") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)
    val name = varchar("name", 100)

    /** What kind it is, to group them on screen. */
    val category = varchar("category", 100).nullable()

    /** Whether every team may book it. If not, only the teams in `facility_teams`. */
    val isAvailableToAll = bool("is_available_to_all").default(false)
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")

    init {
        uniqueIndex("ux_facilities_tenant_name", tenantId, name)
    }
}

/** The teams that may book a facility that is not available to all. The `facility_teams` table. */
object FacilityTeams : Table("facility_teams") {
    val facilityId = reference("facility_id", Facilities, onDelete = ReferenceOption.CASCADE)
    val teamId = reference("team_id", Teams, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(facilityId, teamId)
}

data class Facility(
    val id: UUID,
    val tenantId: UUID,
    val name: String,
    val category: String? = null,
    val isAvailableToAll: Boolean = false,
    /** The teams that may book it, when it is not available to all. */
    val teamIds: Set<UUID> = emptySet(),
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = createdAt,
) {
    /** Whether a member of [teamId] may book it. */
    fun isBookableBy(teamId: UUID?): Boolean = isAvailableToAll || (teamId != null && teamId in teamIds)
}

/** The facilities package. Aggregate root: [Facility], with the teams that may book it. */
class FacilityRepository(private val db: Database) {
    suspend fun find(tenantId: UUID, id: UUID): Facility? =
        db.transaction { Facilities.selectAll().where { (Facilities.tenantId eq tenantId) and (Facilities.id eq id) }.toFacilities().firstOrNull() }

    suspend fun ofTenant(tenantId: UUID): List<Facility> =
        db.transaction { Facilities.selectAll().where { Facilities.tenantId eq tenantId }.orderBy(Facilities.name to SortOrder.ASC).toFacilities() }

    suspend fun findByName(tenantId: UUID, name: String): Facility? =
        db.transaction { Facilities.selectAll().where { (Facilities.tenantId eq tenantId) and (Facilities.name eq name) }.toFacilities().firstOrNull() }

    /**
     * Holds these facilities' rows until the transaction ends, in a fixed order (by ID) so two bookings that need the same facilities never wait on each
     * other in opposite orders. This is what keeps bookings from overlapping. Returns those that exist in the organisation.
     */
    suspend fun lock(tenantId: UUID, ids: Collection<UUID>): List<Facility> =
        db.transaction {
            if (ids.isEmpty()) return@transaction emptyList()
            Facilities.selectAll().where { (Facilities.tenantId eq tenantId) and (Facilities.id inList ids.toSet()) }.orderBy(Facilities.id to SortOrder.ASC).forUpdate().toFacilities()
        }

    suspend fun count(tenantId: UUID): Long = db.transaction { Facilities.select(Facilities.id.count()).where { Facilities.tenantId eq tenantId }.single()[Facilities.id.count()] }

    /** Adds one with its teams. A name that is taken is refused with a duplicate-key error. */
    suspend fun insert(facility: Facility) {
        db.transaction {
            Facilities.insert { it.write(facility) }
            writeTeams(facility)
        }
    }

    /** Adds the facility, or changes the one with its ID; its teams become exactly [Facility.teamIds]. */
    suspend fun save(facility: Facility) {
        db.transaction {
            Facilities.saveWhere({ Facilities.id eq facility.id }) { it.write(facility) }
            FacilityTeams.deleteWhere { facilityId eq facility.id }
            writeTeams(facility)
        }
    }

    /** Those that exist, in whichever organisation. */
    suspend fun findAll(ids: Collection<UUID>): List<Facility> =
        db.transaction { if (ids.isEmpty()) emptyList() else Facilities.selectAll().where { Facilities.id inList ids }.toFacilities() }

    /** Adds many at once with their teams, in two round trips. If one is refused, none are added. */
    suspend fun insertAll(facilities: List<Facility>) {
        db.transaction {
            Facilities.insertAll(facilities) { write(it) }
            FacilityTeams.insertAll(facilities.flatMap { facility -> facility.teamIds.map { facility.id to it } }) { (facilityId, teamId) ->
                this[FacilityTeams.facilityId] = facilityId
                this[FacilityTeams.teamId] = teamId
            }
        }
    }

    /** Deletes it. Refused while it has bookings. */
    suspend fun delete(tenantId: UUID, id: UUID): Boolean = db.transaction { Facilities.deleteWhere { (Facilities.tenantId eq tenantId) and (Facilities.id eq id) } > 0 }

    private fun writeTeams(facility: Facility) {
        if (facility.teamIds.isNotEmpty()) {
            FacilityTeams.batchInsert(facility.teamIds) {
                this[FacilityTeams.facilityId] = facility.id
                this[FacilityTeams.teamId] = it
            }
        }
    }

    private fun org.jetbrains.exposed.v1.jdbc.Query.toFacilities(): List<Facility> {
        val rows = toList()
        if (rows.isEmpty()) return emptyList()
        val ids = rows.map { it[Facilities.id].value }
        val teams = FacilityTeams.selectAll().where { FacilityTeams.facilityId inList ids }.groupBy({ it[FacilityTeams.facilityId].value }, { it[FacilityTeams.teamId].value })
        return rows.map { it.toFacility(teams[it[Facilities.id].value].orEmpty().toSet()) }
    }

    private fun UpdateBuilder<*>.write(f: Facility) {
        this[Facilities.id] = f.id
        this[Facilities.tenantId] = f.tenantId
        this[Facilities.name] = f.name
        this[Facilities.category] = f.category
        this[Facilities.isAvailableToAll] = f.isAvailableToAll
        this[Facilities.createdAt] = f.createdAt
        this[Facilities.updatedAt] = f.updatedAt
    }

    private fun ResultRow.toFacility(teamIds: Set<UUID>) =
        Facility(
            this[Facilities.id].value, this[Facilities.tenantId].value, this[Facilities.name], this[Facilities.category], this[Facilities.isAvailableToAll], teamIds,
            this[Facilities.createdAt], this[Facilities.updatedAt],
        )
}
