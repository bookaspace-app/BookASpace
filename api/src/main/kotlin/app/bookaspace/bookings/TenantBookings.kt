package app.bookaspace.bookings

import app.bookaspace.data.Database
import app.bookaspace.data.Repositories
import app.bookaspace.members.Member
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxSignal
import app.bookaspace.outbox.OutboxWriter
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telemetry.BookASpaceMetrics
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** What is written on a booking, apart from when and where. */
data class BookingDetails(val title: String, val description: String?, val contactName: String?, val contactPhone: String?)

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
 * whatever books it, or moves a booking, locks its row first, and then looks for a clash with a locking read.
 */
class TenantBookings(
    private val db: Database,
    private val signal: OutboxSignal,
    private val outbox: OutboxWriter,
    private val calendarOutbox: CalendarOutbox,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val repos = Repositories(db)

    /** Every booking that has not been cancelled, earliest first. This is what the list shows. */
    suspend fun listAll(tenantId: UUID, facilityId: UUID?, bookedByMemberId: UUID?): List<Booking> =
        repos.bookings.active(tenantId, facilityId = facilityId, bookedByMemberId = bookedByMemberId)

    /** The bookings that share any time with the window, earliest first, cancelled ones left out. */
    suspend fun list(tenantId: UUID, from: Instant, to: Instant, facilityId: UUID?, bookedByMemberId: UUID?, limit: Int): List<Booking> =
        repos.bookings.active(tenantId, from, to, facilityId, bookedByMemberId, limit)

    suspend fun find(tenantId: UUID, id: UUID): Booking? = repos.bookings.find(tenantId, id)?.takeUnless { it.isCancelled }

    /**
     * Makes every one of the slots a booking of [booker]'s, or none of them if any would clash with
     * a booking that is there or with an earlier slot.
     */
    suspend fun create(tenantId: UUID, booker: Member, details: BookingDetails, slots: List<NewSlot>): TenantCreateResult {
        val batchId = if (slots.size > 1) UUID.randomUUID() else null
        val now = clock.instant()
        val rows =
            slots.map { slot ->
                Booking(
                    id = UUID.randomUUID(),
                    tenantId = tenantId,
                    facilityId = slot.facilityId,
                    startsAt = slot.start,
                    endsAt = slot.end,
                    title = details.title,
                    description = details.description,
                    contactName = details.contactName,
                    contactPhone = details.contactPhone,
                    bookedByMemberId = booker.id,
                    teamId = booker.teamId,
                    batchId = batchId,
                    createdAt = now,
                    updatedAt = now,
                )
            }
        val facilityIds = rows.map { it.facilityId }.distinct()

        // Rolled back unless the block finishes, which lets go of the locks
        val result =
            db.transaction(retry = true) {
                repos.facilities.lock(tenantId, facilityIds)

                val from = rows.minOf { it.startsAt }
                val to = rows.maxOf { it.endsAt }
                val existing = facilityIds.flatMap { repos.bookings.overlapping(tenantId, it, from, to, forUpdate = true) }
                val conflicts = findConflicts(rows, existing)
                if (conflicts.isNotEmpty()) return@transaction TenantCreateResult(emptyList(), conflicts)

                repos.bookings.insertAll(rows)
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
    suspend fun update(tenantId: UUID, editor: Member, bookingId: UUID, details: BookingDetails, start: Instant?, end: Instant?): TenantUpdateResult {
        // Which facility to lock has to be known before locking, and locking has to come before the booking itself
        // is, or this and a booking being made could each be waiting for the other
        val known = find(tenantId, bookingId) ?: return TenantUpdateResult(null, null, notFound = true)

        val result =
            db.transaction(retry = true) {
                repos.facilities.lock(tenantId, listOf(known.facilityId))

                val row = repos.bookings.findForUpdate(tenantId, bookingId)
                if (row == null || row.isCancelled) return@transaction TenantUpdateResult(null, null, notFound = true)

                val newStart = start ?: row.startsAt
                val newEnd = end ?: row.endsAt

                // Work out here whether the time moved. The caller's copy can be stale.
                val timeChanged = row.startsAt != newStart || row.endsAt != newEnd
                if (timeChanged) {
                    val clash = repos.bookings.overlapping(tenantId, row.facilityId, newStart, newEnd, excluding = bookingId, forUpdate = true).firstOrNull()
                    if (clash != null) return@transaction TenantUpdateResult(null, clash.id)
                }

                val saved =
                    row.copy(
                        startsAt = newStart,
                        endsAt = newEnd,
                        title = details.title,
                        description = details.description,
                        contactName = details.contactName,
                        contactPhone = details.contactPhone,
                        updatedByMemberId = editor.id,
                        updatedAt = clock.instant(),
                        revision = row.revision + 1,
                    )
                repos.bookings.save(saved)
                outbox.enqueue(
                    tenantId,
                    TelegramBookingPayload.TYPE,
                    TelegramBookingPayload(
                        change = BookingChange.Updated,
                        bookingIds = listOf(row.id),
                        actorMemberId = editor.id,
                        previousStartUtc = if (timeChanged) row.startsAt else null,
                        previousEndUtc = if (timeChanged) row.endsAt else null,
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
    suspend fun cancel(tenantId: UUID, cancelledBy: Member, bookingId: UUID): Boolean {
        val cancelled =
            db.transaction(retry = true) {
                val row = repos.bookings.findForUpdate(tenantId, bookingId)
                if (row == null || row.isCancelled) return@transaction false

                repos.bookings.save(row.cancel(cancelledBy.id, clock.instant()))
                outbox.enqueue(
                    tenantId,
                    TelegramBookingPayload.TYPE,
                    TelegramBookingPayload(change = BookingChange.Cancelled, bookingIds = listOf(bookingId), actorMemberId = cancelledBy.id),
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
        val conflicts = mutableListOf<BookingConflict>()
        for (i in bookings.indices) {
            val booking = bookings[i]
            val there = existing.firstOrNull { it.overlaps(booking.facilityId, booking.startsAt, booking.endsAt) }
            if (there != null) {
                conflicts += BookingConflict(i, there.id, null)
                continue
            }

            val earlier = (0 until i).firstOrNull { bookings[it].overlaps(booking.facilityId, booking.startsAt, booking.endsAt) }
            if (earlier != null) conflicts += BookingConflict(i, null, earlier)
        }

        return conflicts
    }
}
