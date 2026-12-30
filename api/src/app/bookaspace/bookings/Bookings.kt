package app.bookaspace.bookings

import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.isDuplicate
import app.bookaspace.data.saveWhere
import app.bookaspace.facilities.Facilities
import app.bookaspace.members.Members
import app.bookaspace.tenants.Teams
import app.bookaspace.tenants.Tenants
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.java.javaUUID
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** A facility booked for a time. The `bookings` table. */
object Bookings : UUIDTable("bookings") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)

    /** A facility with bookings can't be deleted. */
    val facilityId = reference("facility_id", Facilities, onDelete = ReferenceOption.RESTRICT)
    val startsAt = timestamp("starts_at")
    val endsAt = timestamp("ends_at")

    /** What it is for. */
    val title = varchar("title", TITLE_LENGTH)
    val description = varchar("description", 2000).nullable()

    /** The person to contact about it: copied onto the booking when it was made, not looked up again. */
    val contactName = varchar("contact_name", 200).nullable()
    val contactPhone = varchar("contact_phone", 32).nullable()

    /** Members who are removed stay, so their bookings still say who made them. */
    val bookedByMemberId = reference("booked_by_member_id", Members, onDelete = ReferenceOption.RESTRICT)
    val updatedByMemberId = optReference("updated_by_member_id", Members, onDelete = ReferenceOption.SET_NULL)
    val cancelledByMemberId = optReference("cancelled_by_member_id", Members, onDelete = ReferenceOption.SET_NULL)

    /** The booker's team when it was made, so it stays with the booking if they move. */
    val teamId = optReference("team_id", Teams, onDelete = ReferenceOption.SET_NULL)

    /** The same on every booking made together, so they are told about as one. */
    val batchId = javaUUID("batch_id").nullable()

    /** Goes up with every change, so anything that follows the booking can tell it is out of date. */
    val revision = integer("revision").default(1)
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")
    val cancelledAt = timestamp("cancelled_at").nullable()

    init {
        index("ix_bookings_tenant_facility_time", false, tenantId, facilityId, startsAt, endsAt)
        index("ix_bookings_tenant_starts", false, tenantId, startsAt)
        index("ix_bookings_tenant_booked_by_starts", false, tenantId, bookedByMemberId, startsAt)
    }
}

/** Where a booking is on the organisation's Google calendar. The `booking_calendar_events` table. */
object BookingCalendarEvents : Table("booking_calendar_events") {
    val bookingId = reference("booking_id", Bookings, onDelete = ReferenceOption.CASCADE)
    val calendarId = varchar("calendar_id", 256)
    val eventId = varchar("event_id", 64)

    /** The booking's revision that the event shows. */
    val syncedRevision = integer("synced_revision")
    val syncedAt = timestamp("synced_at")

    override val primaryKey = PrimaryKey(bookingId)
}

data class Booking(
    val id: UUID,
    val tenantId: UUID,
    val facilityId: UUID,
    val startsAt: Instant,
    val endsAt: Instant,
    val title: String,
    val description: String? = null,
    val contactName: String? = null,
    val contactPhone: String? = null,
    val bookedByMemberId: UUID,
    val updatedByMemberId: UUID? = null,
    val cancelledByMemberId: UUID? = null,
    val teamId: UUID? = null,
    val batchId: UUID? = null,
    val revision: Int = 1,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = createdAt,
    /** Cancelled bookings are kept, but no longer stop the facility being booked. */
    val cancelledAt: Instant? = null,
) {
    val isCancelled: Boolean get() = cancelledAt != null

    /** Whether it takes any of the time from [start] to [end] of the same facility. Times that only touch do not overlap. */
    fun overlaps(facilityId: UUID, start: Instant, end: Instant): Boolean = !isCancelled && this.facilityId == facilityId && startsAt < end && endsAt > start

    fun cancel(by: UUID, at: Instant): Booking = copy(cancelledAt = at, cancelledByMemberId = by, updatedByMemberId = by, updatedAt = at, revision = revision + 1)
}

data class BookingCalendarEvent(val bookingId: UUID, val calendarId: String, val eventId: String, val syncedRevision: Int, val syncedAt: Instant = Instant.now())

/** The bookings package. Aggregate root: [Booking]. */
class BookingRepository(private val db: Database) {
    suspend fun find(tenantId: UUID, id: UUID): Booking? =
        db.transaction { Bookings.selectAll().where { (Bookings.tenantId eq tenantId) and (Bookings.id eq id) }.firstOrNull()?.toBooking() }

    /** The booking, held until the transaction ends. */
    suspend fun findForUpdate(tenantId: UUID, id: UUID): Booking? =
        db.transaction { Bookings.selectAll().where { (Bookings.tenantId eq tenantId) and (Bookings.id eq id) }.forUpdate().firstOrNull()?.toBooking() }

    /**
     * The bookings that are not cancelled, by when they start. Only those that take any of the time from [from] to [to] when those are given, only those of
     * [facilityId] or made by [bookedByMemberId] when those are given, and no more than [limit].
     */
    suspend fun active(
        tenantId: UUID,
        from: Instant? = null,
        to: Instant? = null,
        facilityId: UUID? = null,
        bookedByMemberId: UUID? = null,
        limit: Int? = null,
    ): List<Booking> =
        db.transaction {
            val query =
                Bookings.selectAll()
                    .where {
                        (Bookings.tenantId eq tenantId) and Bookings.cancelledAt.isNull() and
                            (if (facilityId == null) Op.TRUE else Bookings.facilityId eq facilityId) and
                            (if (bookedByMemberId == null) Op.TRUE else Bookings.bookedByMemberId eq bookedByMemberId) and
                            (if (to == null) Op.TRUE else Bookings.startsAt less to) and (if (from == null) Op.TRUE else Bookings.endsAt greater from)
                    }
                    .orderBy(Bookings.startsAt to SortOrder.ASC, Bookings.id to SortOrder.ASC)
            (if (limit == null) query else query.limit(limit)).map { it.toBooking() }
        }

    /** What the members made, cancelled or not, by when it starts. */
    suspend fun bookedBy(memberIds: Collection<UUID>): List<Booking> =
        db.transaction {
            if (memberIds.isEmpty()) emptyList() else Bookings.selectAll().where { Bookings.bookedByMemberId inList memberIds }.orderBy(Bookings.startsAt).map { it.toBooking() }
        }

    /** What others made and the members changed or cancelled, by when it starts. */
    suspend fun changedByOthers(memberIds: Collection<UUID>): List<Booking> =
        db.transaction {
            if (memberIds.isEmpty()) return@transaction emptyList()
            Bookings.selectAll()
                .where { (Bookings.bookedByMemberId notInList memberIds) and ((Bookings.cancelledByMemberId inList memberIds) or (Bookings.updatedByMemberId inList memberIds)) }
                .orderBy(Bookings.startsAt)
                .map { it.toBooking() }
        }

    /**
     * The bookings that are not cancelled and take any of the time from [from] to [to] of the facility. With [forUpdate] they are held until the
     * transaction ends: call it after locking the facility, so what is found can't change before the new booking is saved.
     */
    suspend fun overlapping(tenantId: UUID, facilityId: UUID, from: Instant, to: Instant, excluding: UUID? = null, forUpdate: Boolean = false): List<Booking> =
        db.transaction {
            val query =
                Bookings.selectAll().where {
                    (Bookings.tenantId eq tenantId) and (Bookings.facilityId eq facilityId) and Bookings.cancelledAt.isNull() and (Bookings.startsAt less to) and
                        (Bookings.endsAt greater from) and (if (excluding == null) Op.TRUE else Bookings.id neq excluding)
                }
            (if (forUpdate) query.forUpdate() else query).map { it.toBooking() }
        }

    /** How many were made since [since], cancelled or not. */
    suspend fun countCreatedSince(tenantId: UUID, since: Instant): Long =
        db.transaction { Bookings.select(Bookings.id.count()).where { (Bookings.tenantId eq tenantId) and (Bookings.createdAt greater since) }.single()[Bookings.id.count()] }

    /** Every booking of the organisation, cancelled ones included, by when they start. */
    suspend fun ofTenant(tenantId: UUID): List<Booking> =
        db.transaction { Bookings.selectAll().where { Bookings.tenantId eq tenantId }.orderBy(Bookings.startsAt to SortOrder.ASC, Bookings.id to SortOrder.ASC).map { it.toBooking() } }

    /** How many each organisation made since [since], cancelled or not; those that made none are not in it. */
    suspend fun countCreatedSinceByTenant(since: Instant): Map<UUID, Int> =
        db.transaction {
            val count = Bookings.id.count()
            Bookings.select(Bookings.tenantId, count).where { Bookings.createdAt greater since }.groupBy(Bookings.tenantId).associate { it[Bookings.tenantId].value to it[count].toInt() }
        }

    /** Whether anything was ever booked on the facility, cancelled or not. */
    suspend fun existsForFacility(tenantId: UUID, facilityId: UUID): Boolean =
        db.transaction { !Bookings.select(Bookings.id).where { (Bookings.tenantId eq tenantId) and (Bookings.facilityId eq facilityId) }.limit(1).empty() }

    suspend fun countForTeam(tenantId: UUID, teamId: UUID): Long =
        db.transaction { Bookings.select(Bookings.id.count()).where { (Bookings.tenantId eq tenantId) and (Bookings.teamId eq teamId) }.single()[Bookings.id.count()] }

    suspend fun insert(booking: Booking) {
        db.transaction { Bookings.insert { it.write(booking) } }
    }

    /** Adds many at once, a lot quicker than one at a time. */
    suspend fun insertAll(bookings: List<Booking>) {
        db.transaction { bookings.chunked(500).forEach { chunk -> Bookings.insertAll(chunk) { write(it) } } }
    }

    /** How many are not cancelled. */
    suspend fun countActive(tenantId: UUID): Long =
        db.transaction { Bookings.select(Bookings.id.count()).where { (Bookings.tenantId eq tenantId) and Bookings.cancelledAt.isNull() }.single()[Bookings.id.count()] }

    /** Adds the booking, or changes the one with its ID. */
    suspend fun save(booking: Booking) {
        db.transaction { Bookings.saveWhere({ Bookings.id eq booking.id }) { it.write(booking) } }
    }

    /** Those that exist, in whichever organisation. */
    suspend fun findAll(ids: Collection<UUID>): List<Booking> =
        db.transaction { if (ids.isEmpty()) emptyList() else Bookings.selectAll().where { Bookings.id inList ids }.map { it.toBooking() } }

    suspend fun delete(tenantId: UUID, id: UUID): Boolean = db.transaction { Bookings.deleteWhere { (Bookings.tenantId eq tenantId) and (Bookings.id eq id) } > 0 }

    suspend fun calendarEvent(bookingId: UUID): BookingCalendarEvent? =
        db.transaction { BookingCalendarEvents.selectAll().where { BookingCalendarEvents.bookingId eq bookingId }.firstOrNull()?.toEvent() }

    suspend fun calendarEvents(bookingIds: Collection<UUID>): List<BookingCalendarEvent> =
        db.transaction {
            if (bookingIds.isEmpty()) emptyList() else BookingCalendarEvents.selectAll().where { BookingCalendarEvents.bookingId inList bookingIds }.map { it.toEvent() }
        }

    /** The revision the booking is at now, by a read that sees what other transactions have committed. Null if there is no such booking. */
    suspend fun currentRevision(id: UUID): Int? = db.transaction { Bookings.select(Bookings.revision).where { Bookings.id eq id }.firstOrNull()?.get(Bookings.revision) }

    /** The bookings that are not cancelled and have not ended by [since], with their revision. */
    suspend fun revisionsEndingAfter(tenantId: UUID, since: Instant): Map<UUID, Int> =
        db.transaction {
            Bookings.select(Bookings.id, Bookings.revision)
                .where { (Bookings.tenantId eq tenantId) and Bookings.cancelledAt.isNull() and (Bookings.endsAt greater since) }
                .associate { it[Bookings.id].value to it[Bookings.revision] }
        }

    /** Which of [ids] are cancelled. */
    suspend fun cancelledAmong(tenantId: UUID, ids: Collection<UUID>): List<UUID> =
        db.transaction {
            if (ids.isEmpty()) emptyList()
            else Bookings.select(Bookings.id).where { (Bookings.tenantId eq tenantId) and Bookings.cancelledAt.isNotNull() and (Bookings.id inList ids) }.map { it[Bookings.id].value }
        }

    /** The revision each booking of the organisation had when it was last sent to [calendarId]. */
    suspend fun syncedRevisions(tenantId: UUID, calendarId: String): Map<UUID, Int> =
        db.transaction {
            BookingCalendarEvents.join(Bookings, JoinType.INNER, BookingCalendarEvents.bookingId, Bookings.id)
                .select(BookingCalendarEvents.bookingId, BookingCalendarEvents.syncedRevision)
                .where { (Bookings.tenantId eq tenantId) and (BookingCalendarEvents.calendarId eq calendarId) }
                .associate { it[BookingCalendarEvents.bookingId].value to it[BookingCalendarEvents.syncedRevision] }
        }

    /**
     * Says that the event shows [event]'s revision. Never goes back to an older one, as another instance may have sent a newer one, and when two say it at once
     * the one that is late finds it is said already.
     */
    suspend fun recordCalendarEvent(event: BookingCalendarEvent) {
        db.transaction {
            val updated =
                BookingCalendarEvents.update(
                    {
                        (BookingCalendarEvents.bookingId eq event.bookingId) and
                            ((BookingCalendarEvents.calendarId neq event.calendarId) or (BookingCalendarEvents.syncedRevision less event.syncedRevision))
                    },
                ) {
                    it[calendarId] = event.calendarId
                    it[eventId] = event.eventId
                    it[syncedRevision] = event.syncedRevision
                    it[syncedAt] = event.syncedAt
                }
            if (updated == 0 && BookingCalendarEvents.select(BookingCalendarEvents.bookingId).where { BookingCalendarEvents.bookingId eq event.bookingId }.empty()) {
                try {
                    BookingCalendarEvents.insert { it.write(event) }
                } catch (e: Exception) {
                    if (!e.isDuplicate()) throw e
                }
            }
        }
    }

    suspend fun saveCalendarEvent(event: BookingCalendarEvent) {
        db.transaction { BookingCalendarEvents.saveWhere({ BookingCalendarEvents.bookingId eq event.bookingId }) { it.write(event) } }
    }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertCalendarEvents(events: List<BookingCalendarEvent>) {
        db.transaction { BookingCalendarEvents.insertAll(events) { write(it) } }
    }

    suspend fun deleteCalendarEvent(bookingId: UUID) {
        db.transaction { BookingCalendarEvents.deleteWhere { BookingCalendarEvents.bookingId eq bookingId } }
    }

    private fun UpdateBuilder<*>.write(e: BookingCalendarEvent) {
        this[BookingCalendarEvents.bookingId] = e.bookingId
        this[BookingCalendarEvents.calendarId] = e.calendarId
        this[BookingCalendarEvents.eventId] = e.eventId
        this[BookingCalendarEvents.syncedRevision] = e.syncedRevision
        this[BookingCalendarEvents.syncedAt] = e.syncedAt
    }

    private fun UpdateBuilder<*>.write(b: Booking) {
        this[Bookings.id] = b.id
        this[Bookings.tenantId] = b.tenantId
        this[Bookings.facilityId] = b.facilityId
        this[Bookings.startsAt] = b.startsAt
        this[Bookings.endsAt] = b.endsAt
        this[Bookings.title] = b.title
        this[Bookings.description] = b.description
        this[Bookings.contactName] = b.contactName
        this[Bookings.contactPhone] = b.contactPhone
        this[Bookings.bookedByMemberId] = b.bookedByMemberId
        this[Bookings.updatedByMemberId] = b.updatedByMemberId
        this[Bookings.cancelledByMemberId] = b.cancelledByMemberId
        this[Bookings.teamId] = b.teamId
        this[Bookings.batchId] = b.batchId
        this[Bookings.revision] = b.revision
        this[Bookings.createdAt] = b.createdAt
        this[Bookings.updatedAt] = b.updatedAt
        this[Bookings.cancelledAt] = b.cancelledAt
    }

    private fun ResultRow.toBooking() =
        Booking(
            this[Bookings.id].value, this[Bookings.tenantId].value, this[Bookings.facilityId].value, this[Bookings.startsAt], this[Bookings.endsAt], this[Bookings.title],
            this[Bookings.description], this[Bookings.contactName], this[Bookings.contactPhone], this[Bookings.bookedByMemberId].value, this[Bookings.updatedByMemberId]?.value,
            this[Bookings.cancelledByMemberId]?.value, this[Bookings.teamId]?.value, this[Bookings.batchId], this[Bookings.revision], this[Bookings.createdAt],
            this[Bookings.updatedAt], this[Bookings.cancelledAt],
        )

    private fun ResultRow.toEvent() =
        BookingCalendarEvent(
            this[BookingCalendarEvents.bookingId].value, this[BookingCalendarEvents.calendarId], this[BookingCalendarEvents.eventId], this[BookingCalendarEvents.syncedRevision],
            this[BookingCalendarEvents.syncedAt],
        )
}
