package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.PhoneNumbers
import app.bookaspace.fbs.data.TenantTimeZone
import app.bookaspace.fbs.data.legacy.Bookings
import app.bookaspace.fbs.data.legacy.Facilities
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.legacy.TenantMembers
import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.outbox.BookingChange
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.OutboxWriter
import app.bookaspace.fbs.outbox.TelegramBookingPayload
import app.bookaspace.fbs.repository.DefaultTenant
import app.bookaspace.fbs.telemetry.FbsMetrics
import java.time.Clock
import java.time.ZoneId
import java.util.UUID
import app.bookaspace.fbs.data.entities.Booking as DataBooking
import app.bookaspace.fbs.data.entities.Facility as DataFacility

/**
 * Keeps bookings in the database, for the tenant named by `Storage:TenantSlug`.
 *
 * A facility is never booked twice at once because everything that could book it, or move a booking
 * onto it, first takes a lock on the facility's row, and only then looks for a clash. Looking has to be
 * a locking read (`FOR UPDATE`): TiDB reads inside a transaction as of when it began, so an ordinary
 * read after waiting for the lock still can't see what the transaction that held it has just booked,
 * and both go ahead. A locking read sees what has been committed. Nothing locks the gap a new booking
 * would go into, which is why it is the facility that is locked. See docs/adr/spikes/s3-tidb-concurrency.
 *
 * Whoever made a booking is fixed. A change records who made it as `UpdatedByMemberId`, and
 * cancelling keeps the booking, marked as cancelled, so nothing that refers to it is left dangling.
 */
class DatabaseBookingService(
    private val db: Database,
    private val tenant: DefaultTenant,
    private val signal: OutboxSignal,
    private val outbox: OutboxWriter,
    private val calendarOutbox: CalendarOutbox,
    private val metrics: FbsMetrics,
    private val clock: Clock = Clock.systemUTC(),
) : BookingService {
    override suspend fun list(): List<Booking> {
        val snapshot = load()
        val rows = db.select(Bookings, "WHERE TenantId = ? AND CancelledAt IS NULL ORDER BY StartUtc", snapshot.tenant.id)

        return rows.map(snapshot::toBooking)
    }

    override suspend fun find(id: UUID): Booking? {
        val snapshot = load()
        val row = db.selectOne(Bookings, "WHERE Id = ? AND TenantId = ? AND CancelledAt IS NULL", id, snapshot.tenant.id)

        return row?.let(snapshot::toBooking)
    }

    override fun canStore(booking: Booking): Boolean =
        (booking.conduct?.length ?: 0) <= CONDUCT_LENGTH &&
            (booking.description?.length ?: 0) <= DESCRIPTION_LENGTH &&
            (booking.pocName?.length ?: 0) <= POC_NAME_LENGTH &&
            (booking.pocPhone?.length ?: 0) <= POC_PHONE_LENGTH

    override suspend fun create(bookings: List<Booking>): CreateResult {
        // The block can be run again (see Database.transaction), so what it makes is made in it, and what must happen once happens after it
        var created: List<DataBooking> = emptyList()
        val result = db.legacyTransaction(retry = true) {
            val snapshot = load()
            val tenantId = snapshot.tenant.id
            val batchId = if (bookings.size > 1) UUID.randomUUID() else null
            val rows = bookings.map { snapshot.toRow(it, batchId) }
            val facilityIds = rows.map { it.facilityId }.distinct().sortedBy { it.toString() }

            // Leaving without committing rolls the transaction back, and lets go of the locks
            BookingLocks.lockFacilities(db, tenantId, facilityIds)

            val existing = BookingLocks.findBookingsBetween(
                db,
                tenantId,
                facilityIds,
                rows.minOf { it.startUtc },
                rows.maxOf { it.endUtc },
                excluding = null,
            )
            val conflicts = BookingOverlaps.find(bookings, existing.map(snapshot::toBooking))
            if (conflicts.isNotEmpty()) {
                metrics.bookingClashes.add(1)
                return@legacyTransaction CreateResult(conflicts)
            }

            db.insertAll(Bookings, rows)
            outbox.enqueue(
                tenantId,
                TelegramBookingPayload.TYPE,
                TelegramBookingPayload(
                    change = BookingChange.Created,
                    bookingIds = rows.map { it.id },
                    actorMemberId = rows[0].bookedByMemberId,
                ),
            )
            calendarOutbox.enqueue(tenantId, rows.map { it.id })
            created = rows
            CreateResult(emptyList())
        }

        if (!result.succeeded) return result

        signal.notifyNew()
        metrics.bookingsMade.add(created.size.toLong())

        for (i in bookings.indices) {
            bookings[i].id = created[i].id
        }

        return result
    }

    override suspend fun update(updated: Booking, updatedByPhone: String, checkForClash: Boolean): UpdateResult {
        var saved = false
        val result = db.legacyTransaction(retry = true) {
            saved = false
            val snapshot = load()
            val tenantId = snapshot.tenant.id
            val bookingId = updated.id
            val editor = snapshot.memberByPhone(updatedByPhone)
            val facility = snapshot.facilityByName(updated.facilityName)

            // Which facilities to lock has to be known before locking, and locking has to come before the
            // booking itself is, or this and a booking being made could each be waiting for the other
            val known = db.selectOne(Bookings, "WHERE Id = ? AND TenantId = ? AND CancelledAt IS NULL", bookingId, tenantId)
                ?: throw NoSuchElementException("Booking $bookingId does not exist.")

            BookingLocks.lockFacilities(db, tenantId, listOf(known.facilityId, facility.id).distinct().sortedBy { it.toString() })

            val row = db.selectOne(Bookings, "WHERE Id = ? AND TenantId = ? FOR UPDATE", bookingId, tenantId)
            if (row == null || row.cancelledAt != null || row.facilityId != known.facilityId) {
                throw NoSuchElementException("Booking $bookingId does not exist.")
            }

            val start = updated.startDateTime?.toInstant() ?: row.startUtc
            val end = updated.endDateTime?.toInstant() ?: row.endUtc

            // Work out here whether the time moved. The caller's copy can be stale.
            val moved = row.facilityId != facility.id || row.startUtc != start || row.endUtc != end
            if (checkForClash || moved) {
                val clash = BookingLocks.findBookingsBetween(db, tenantId, listOf(facility.id), start, end, excluding = bookingId).firstOrNull()
                if (clash != null) {
                    metrics.bookingClashes.add(1)
                    return@legacyTransaction UpdateResult(null, clash.id)
                }
            }

            val now = clock.instant()
            val previousStart = row.startUtc
            val previousEnd = row.endUtc
            val timeChanged = previousStart != start || previousEnd != end
            val revision = row.revision + 1

            // Only these, so who made the booking can't be changed by it
            db.execute(
                "UPDATE Booking SET FacilityId = ?, StartUtc = ?, EndUtc = ?, Conduct = ?, Description = ?, PocName = ?, PocPhone = ?, " +
                    "UpdatedByMemberId = ?, UpdatedAt = ?, Revision = ? WHERE Id = ?",
                facility.id,
                start,
                end,
                updated.conduct ?: "",
                updated.description,
                updated.pocName,
                updated.pocPhone,
                editor.id,
                now,
                revision,
                row.id,
            )
            outbox.enqueue(
                tenantId,
                TelegramBookingPayload.TYPE,
                TelegramBookingPayload(
                    change = BookingChange.Updated,
                    bookingIds = listOf(row.id),
                    actorMemberId = editor.id,
                    previousStartUtc = if (timeChanged) previousStart else null,
                    previousEndUtc = if (timeChanged) previousEnd else null,
                ),
            )
            calendarOutbox.enqueue(tenantId, listOf(row.id))
            saved = true

            UpdateResult(
                snapshot.toBooking(
                    row.copy(
                        facilityId = facility.id,
                        startUtc = start,
                        endUtc = end,
                        conduct = updated.conduct ?: "",
                        description = updated.description,
                        pocName = updated.pocName,
                        pocPhone = updated.pocPhone,
                        updatedByMemberId = editor.id,
                        updatedAt = now,
                        revision = revision,
                    ),
                ),
                null,
            )
        }

        if (saved) {
            signal.notifyNew()
            metrics.bookingsChanged.add(1)
        }

        return result
    }

    override suspend fun delete(id: UUID, cancelledByPhone: String) {
        val snapshot = load()
        val tenantId = snapshot.tenant.id
        val cancelledById = snapshot.memberByPhone(cancelledByPhone).id
        val now = clock.instant()

        // Cancelling something already cancelled changes nothing, and tells nobody
        val cancelled = db.legacyTransaction {
            val count = db.execute(
                "UPDATE Booking SET CancelledAt = ?, CancelledByMemberId = ?, UpdatedByMemberId = ?, UpdatedAt = ?, Revision = Revision + 1 " +
                    "WHERE Id = ? AND TenantId = ? AND CancelledAt IS NULL",
                now,
                cancelledById,
                cancelledById,
                now,
                id,
                tenantId,
            )
            if (count == 0) return@legacyTransaction false

            outbox.enqueue(
                tenantId,
                TelegramBookingPayload.TYPE,
                TelegramBookingPayload(change = BookingChange.Cancelled, bookingIds = listOf(id), actorMemberId = cancelledById),
            )
            calendarOutbox.enqueue(tenantId, listOf(id))
            true
        }

        if (!cancelled) return

        signal.notifyNew()
        metrics.bookingsCancelled.add(1)
    }

    private suspend fun load(): Snapshot {
        val current = tenant.get()
        val facilities = db.select(Facilities, "WHERE TenantId = ?", current.id)
        // Including those who have left: what they booked is still theirs
        val members = db.select(TenantMembers, "WHERE TenantId = ?", current.id)

        return Snapshot(current, TenantTimeZone.of(current), facilities, members)
    }

    /** What is needed to turn bookings into rows, and rows into bookings. */
    private inner class Snapshot(val tenant: Tenant, private val zone: ZoneId, facilities: List<DataFacility>, members: List<TenantMember>) {
        private val facilitiesById = facilities.associateByUnique { it.id }
        private val facilitiesByName = facilities.associateByUnique { it.name }
        private val membersById = members.associateByUnique { it.id }
        private val membersByPhone = members.filter { it.phone != null }.associateByUnique { it.phone!! }

        fun facilityByName(name: String?): DataFacility =
            name?.let { facilitiesByName[it] } ?: throw IllegalStateException("Facility '$name' does not exist.")

        fun memberByPhone(phone: String?): TenantMember =
            PhoneNumbers.toStored(phone)?.let { membersByPhone[it] } ?: throw IllegalStateException("'$phone' is not a member.")

        fun toRow(booking: Booking, batchId: UUID?): DataBooking {
            val facility = facilityByName(booking.facilityName)
            val member = memberByPhone(booking.userPhone)
            val now = clock.instant()

            return DataBooking(
                id = UUID.randomUUID(),
                tenantId = tenant.id,
                facilityId = facility.id,
                startUtc = booking.startDateTime!!.toInstant(),
                endUtc = booking.endDateTime!!.toInstant(),
                conduct = booking.conduct ?: "",
                description = booking.description,
                pocName = booking.pocName,
                pocPhone = booking.pocPhone,
                bookedByMemberId = member.id,
                unitId = member.unitId,
                batchId = batchId,
                revision = 1,
                createdAt = now,
                updatedAt = now,
            )
        }

        fun toBooking(row: DataBooking): Booking =
            Booking(
                id = row.id,
                facilityName = facilitiesById[row.facilityId]?.name,
                startDateTime = row.startUtc.atZone(zone).toOffsetDateTime(),
                endDateTime = row.endUtc.atZone(zone).toOffsetDateTime(),
                conduct = row.conduct,
                description = row.description,
                pocName = row.pocName,
                pocPhone = row.pocPhone,
                userPhone = membersById[row.bookedByMemberId]?.let { PhoneNumbers.toApi(it.phone) },
            )
    }

    /** C#'s `ToDictionary`, which refuses two with the same key. */
    private fun <K, V> List<V>.associateByUnique(key: (V) -> K): Map<K, V> {
        val map = HashMap<K, V>(size)
        for (item in this) {
            val k = key(item)
            if (map.put(k, item) != null) throw IllegalArgumentException("An item with the same key has already been added. Key: $k")
        }

        return map
    }

    private companion object {
        // The most each column holds, see the Booking entity
        const val CONDUCT_LENGTH = 200
        const val DESCRIPTION_LENGTH = 2000
        const val POC_NAME_LENGTH = 200
        const val POC_PHONE_LENGTH = 32
    }
}
