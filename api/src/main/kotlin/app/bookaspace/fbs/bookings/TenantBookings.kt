package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.legacy.Bookings
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.outbox.BookingChange
import app.bookaspace.fbs.outbox.CalendarOutbox
import app.bookaspace.fbs.outbox.OutboxSignal
import app.bookaspace.fbs.outbox.OutboxWriter
import app.bookaspace.fbs.outbox.TelegramBookingPayload
import app.bookaspace.fbs.telemetry.FbsMetrics
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** What is written on a booking, apart from when and where. */
data class BookingDetails(val conduct: String, val description: String?, val pocName: String?, val pocPhone: String?)

data class NewSlot(val facilityId: UUID, val start: Instant, val end: Instant)

class TenantCreateResult(val created: List<Booking>, val conflicts: List<BookingConflict>) {
    val succeeded: Boolean get() = conflicts.isEmpty()
}

/**
 * @property updated The booking as saved, or null if it wasn't.
 * @property clashesWith The booking that stopped it being saved.
 * @property notFound Whether it was cancelled, or gone, by the time it was locked.
 */
class TenantUpdateResult(val updated: Booking?, val clashesWith: UUID?, val notFound: Boolean = false)

/**
 * The bookings of an organisation, made by its members. Who is making a change, and which organisation, are
 * given, never looked up here, and every read and write is of that organisation's bookings only.
 *
 * The facility is never booked twice at the same time for the same reason as in `DatabaseBookingService`:
 * whatever books it, or moves a booking, locks its row first, and then looks for a clash with a locking read, see [BookingLocks].
 */
class TenantBookings(
    private val db: Database,
    private val signal: OutboxSignal,
    private val outbox: OutboxWriter,
    private val calendarOutbox: CalendarOutbox,
    private val metrics: FbsMetrics,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Every booking that has not been cancelled, earliest first. This is what the list shows. */
    suspend fun listAll(tenantId: UUID, facilityId: UUID?, bookedByMemberId: UUID?): List<Booking> {
        val args = mutableListOf<Any?>(tenantId)
        val sql = StringBuilder("WHERE TenantId = ? AND CancelledAt IS NULL")
        if (facilityId != null) {
            sql.append(" AND FacilityId = ?")
            args += facilityId
        }
        if (bookedByMemberId != null) {
            sql.append(" AND BookedByMemberId = ?")
            args += bookedByMemberId
        }
        sql.append(" ORDER BY StartUtc, Id")
        return db.select(Bookings, sql.toString(), *args.toTypedArray())
    }

    /** The bookings that share any time with the window, earliest first, cancelled ones left out. */
    suspend fun list(tenantId: UUID, from: Instant, to: Instant, facilityId: UUID?, bookedByMemberId: UUID?, limit: Int): List<Booking> {
        val args = mutableListOf<Any?>(tenantId, to, from)
        val sql = StringBuilder("WHERE TenantId = ? AND CancelledAt IS NULL AND StartUtc < ? AND EndUtc > ?")
        if (facilityId != null) {
            sql.append(" AND FacilityId = ?")
            args += facilityId
        }
        if (bookedByMemberId != null) {
            sql.append(" AND BookedByMemberId = ?")
            args += bookedByMemberId
        }
        sql.append(" ORDER BY StartUtc, Id LIMIT $limit")
        return db.select(Bookings, sql.toString(), *args.toTypedArray())
    }

    suspend fun find(tenantId: UUID, id: UUID): Booking? = db.selectOne(Bookings, "WHERE Id = ? AND TenantId = ? AND CancelledAt IS NULL", id, tenantId)

    /**
     * Makes every one of the slots a booking of [booker]'s, or none of them if any would clash with
     * a booking that is there or with an earlier slot.
     */
    suspend fun create(tenantId: UUID, booker: TenantMember, details: BookingDetails, slots: List<NewSlot>): TenantCreateResult {
        val batchId = if (slots.size > 1) UUID.randomUUID() else null
        val now = clock.instant()
        val rows =
            slots.map { slot ->
                Booking(
                    id = UUID.randomUUID(),
                    tenantId = tenantId,
                    facilityId = slot.facilityId,
                    startUtc = slot.start,
                    endUtc = slot.end,
                    conduct = details.conduct,
                    description = details.description,
                    pocName = details.pocName,
                    pocPhone = details.pocPhone,
                    bookedByMemberId = booker.id,
                    unitId = booker.unitId,
                    batchId = batchId,
                    revision = 1,
                    createdAt = now,
                    updatedAt = now,
                )
            }
        val facilityIds = rows.map { it.facilityId }.distinct().sortedBy { it.toString() }

        // Rolled back unless the block finishes, which lets go of the locks
        val result =
            db.legacyTransaction(retry = true) {
                BookingLocks.lockFacilities(db, tenantId, facilityIds)

                val existing = BookingLocks.findBookingsBetween(db, tenantId, facilityIds, rows.minOf { it.startUtc }, rows.maxOf { it.endUtc }, excluding = null)
                val conflicts = findConflicts(rows, existing)
                if (conflicts.isNotEmpty()) return@legacyTransaction TenantCreateResult(emptyList(), conflicts)

                db.insertAll(Bookings, rows)
                outbox.enqueue(
                    tenantId,
                    TelegramBookingPayload.TYPE,
                    TelegramBookingPayload(change = BookingChange.Created, bookingIds = rows.map { it.id }, actorMemberId = booker.id),
                )
                calendarOutbox.enqueue(tenantId, rows.map { it.id })
                TenantCreateResult(rows, emptyList())
            }

        if (result.succeeded) {
            signal.notifyNew()
            metrics.bookingsMade.add(rows.size.toLong())
        } else {
            metrics.bookingClashes.add(1)
        }

        return result
    }

    /** Saves a booking's new details, and its new time if it is given. Who made it, and where it is, never change. */
    suspend fun update(tenantId: UUID, editor: TenantMember, bookingId: UUID, details: BookingDetails, start: Instant?, end: Instant?): TenantUpdateResult {
        // Which facility to lock has to be known before locking, and locking has to come before the booking itself
        // is, or this and a booking being made could each be waiting for the other
        val known = find(tenantId, bookingId) ?: return TenantUpdateResult(null, null, notFound = true)

        val result =
            db.legacyTransaction(retry = true) {
                BookingLocks.lockFacilities(db, tenantId, listOf(known.facilityId))

                val row =
                    db.queryOne("SELECT ${Bookings.columnList("b")} FROM Booking b WHERE b.Id = ? AND b.TenantId = ? FOR UPDATE", bookingId, tenantId) { Bookings.read(it) }
                if (row == null || row.cancelledAt != null) return@legacyTransaction TenantUpdateResult(null, null, notFound = true)

                val newStart = start ?: row.startUtc
                val newEnd = end ?: row.endUtc

                // Work out here whether the time moved. The caller's copy can be stale.
                val timeChanged = row.startUtc != newStart || row.endUtc != newEnd
                if (timeChanged) {
                    val clash = BookingLocks.findBookingsBetween(db, tenantId, listOf(row.facilityId), newStart, newEnd, excluding = bookingId).firstOrNull()
                    if (clash != null) return@legacyTransaction TenantUpdateResult(null, clash.id)
                }

                val saved =
                    row.copy(
                        startUtc = newStart,
                        endUtc = newEnd,
                        conduct = details.conduct,
                        description = details.description,
                        pocName = details.pocName,
                        pocPhone = details.pocPhone,
                        updatedByMemberId = editor.id,
                        updatedAt = clock.instant(),
                        revision = row.revision + 1,
                    )

                // Only these, so who made the booking, and what for, can't be changed by it
                db.execute(
                    "UPDATE Booking SET StartUtc = ?, EndUtc = ?, Conduct = ?, Description = ?, PocName = ?, PocPhone = ?, UpdatedByMemberId = ?, UpdatedAt = ?, Revision = ? WHERE Id = ?",
                    saved.startUtc,
                    saved.endUtc,
                    saved.conduct,
                    saved.description,
                    saved.pocName,
                    saved.pocPhone,
                    saved.updatedByMemberId,
                    saved.updatedAt,
                    saved.revision,
                    saved.id,
                )
                outbox.enqueue(
                    tenantId,
                    TelegramBookingPayload.TYPE,
                    TelegramBookingPayload(
                        change = BookingChange.Updated,
                        bookingIds = listOf(row.id),
                        actorMemberId = editor.id,
                        previousStartUtc = if (timeChanged) row.startUtc else null,
                        previousEndUtc = if (timeChanged) row.endUtc else null,
                    ),
                )
                calendarOutbox.enqueue(tenantId, listOf(row.id))
                TenantUpdateResult(saved, null)
            }

        if (result.updated != null) {
            signal.notifyNew()
            metrics.bookingsChanged.add(1)
        } else if (result.clashesWith != null) {
            metrics.bookingClashes.add(1)
        }

        return result
    }

    /**
     * Cancels it, and keeps it. Cancelling something already cancelled changes nothing, and tells nobody.
     *
     * @return Whether it was cancelled by this.
     */
    suspend fun cancel(tenantId: UUID, cancelledBy: TenantMember, bookingId: UUID): Boolean {
        val cancelledById = cancelledBy.id

        val cancelled =
            db.legacyTransaction(retry = true) {
                val now = clock.instant()
                val changed =
                    db.execute(
                        "UPDATE Booking SET CancelledAt = ?, CancelledByMemberId = ?, UpdatedByMemberId = ?, UpdatedAt = ?, Revision = Revision + 1 " +
                            "WHERE Id = ? AND TenantId = ? AND CancelledAt IS NULL",
                        now,
                        cancelledById,
                        cancelledById,
                        now,
                        bookingId,
                        tenantId,
                    )
                if (changed == 0) return@legacyTransaction false

                outbox.enqueue(
                    tenantId,
                    TelegramBookingPayload.TYPE,
                    TelegramBookingPayload(change = BookingChange.Cancelled, bookingIds = listOf(bookingId), actorMemberId = cancelledById),
                )
                calendarOutbox.enqueue(tenantId, listOf(bookingId))
                true
            }

        if (cancelled) {
            signal.notifyNew()
            metrics.bookingsCancelled.add(1)
        }

        return cancelled
    }

    /**
     * Every one of the new bookings that clashes with one that is there already, or failing that with an earlier one
     * in the list. Bookings that touch, one ending as the next starts, don't clash.
     */
    private fun findConflicts(bookings: List<Booking>, existing: List<Booking>): List<BookingConflict> {
        fun overlap(a: Booking, b: Booking) = a.facilityId == b.facilityId && a.startUtc < b.endUtc && a.endUtc > b.startUtc

        val conflicts = mutableListOf<BookingConflict>()
        for (i in bookings.indices) {
            val booking = bookings[i]
            val there = existing.firstOrNull { overlap(it, booking) }
            if (there != null) {
                conflicts += BookingConflict(i, there.id, null)
                continue
            }

            val earlier = (0 until i).firstOrNull { overlap(bookings[it], booking) }
            if (earlier != null) conflicts += BookingConflict(i, null, earlier)
        }

        return conflicts
    }
}
