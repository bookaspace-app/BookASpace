package app.bookaspace.bookings

import app.bookaspace.data.Database
import app.bookaspace.facilities.FacilityRepository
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
data class BookingDetails(val title: String, val description: String?, val contactName: String?, val contactPhone: String?) {
    /** Whether the texts are short enough to be kept. */
    fun fits(): Boolean =
        (description?.length ?: 0) <= DESCRIPTION_LENGTH && (contactName?.length ?: 0) <= CONTACT_NAME_LENGTH && (contactPhone?.length ?: 0) <= CONTACT_PHONE_LENGTH
}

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
 * The bookings of an organisation, made by its members. Who is making a change, and which organisation, are given, never looked up here, and every read and
 * write is of that organisation's bookings only.
 *
 * A facility is never booked twice at the same time because everything that could book it, or move a booking onto it, first takes a lock on the facility's
 * row, and only then looks for a clash. Looking has to be a locking read (`FOR UPDATE`): TiDB reads inside a transaction as of when it began, so an ordinary
 * read after waiting for the lock still can't see what the transaction that held it has just booked, and both go ahead. A locking read sees what has been
 * committed. Nothing locks the gap a new booking would go into, which is why it is the facility that is locked. The change, and the outbox messages that
 * tell people about it, are written in the same transaction. See docs/adr/spikes/s3-tidb-concurrency.
 */
class TenantBookings(
    private val db: Database,
    private val signal: OutboxSignal,
    private val outbox: OutboxWriter,
    private val calendarOutbox: CalendarOutbox,
    private val metrics: BookASpaceMetrics,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val bookings = BookingRepository(db)
    private val facilities = FacilityRepository(db)

    /** Every booking that has not been cancelled, earliest first. This is what the list shows. */
    suspend fun listAll(tenantId: UUID, facilityId: UUID?, bookedByMemberId: UUID?): List<Booking> = bookings.active(tenantId, facilityId = facilityId, bookedByMemberId = bookedByMemberId)

    /** The bookings that share any time with the window, earliest first, cancelled ones left out. */
    suspend fun list(tenantId: UUID, from: Instant, to: Instant, facilityId: UUID?, bookedByMemberId: UUID?, limit: Int): List<Booking> =
        bookings.active(tenantId, from, to, facilityId, bookedByMemberId, limit)

    suspend fun find(tenantId: UUID, id: UUID): Booking? = bookings.find(tenantId, id)?.takeUnless { it.isCancelled }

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
        val byFacility = rows.groupBy { it.facilityId }

        // Rolled back unless the block finishes, which lets go of the locks
        val result =
            db.transaction(retry = true) {
                facilities.lock(tenantId, byFacility.keys)

                val existing = byFacility.flatMap { (facilityId, of) -> bookings.overlapping(tenantId, facilityId, of.minOf { it.startsAt }, of.maxOf { it.endsAt }, forUpdate = true) }
                val conflicts = BookingOverlaps.find(rows, existing)
                if (conflicts.isNotEmpty()) return@transaction TenantCreateResult(emptyList(), conflicts)

                bookings.insertAll(rows)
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
                facilities.lock(tenantId, listOf(known.facilityId))

                val row = bookings.findForUpdate(tenantId, bookingId)?.takeUnless { it.isCancelled } ?: return@transaction TenantUpdateResult(null, null, notFound = true)

                val newStart = start ?: row.startsAt
                val newEnd = end ?: row.endsAt

                // Work out here whether the time moved. The caller's copy can be stale.
                val timeChanged = BookingRules.timeChanged(row, start, end)
                if (timeChanged) {
                    val clash = bookings.overlapping(tenantId, row.facilityId, newStart, newEnd, excluding = bookingId, forUpdate = true).firstOrNull()
                    if (clash != null) return@transaction TenantUpdateResult(null, clash.id)
                }

                val now = clock.instant()
                val saved =
                    row.copy(
                        startsAt = newStart,
                        endsAt = newEnd,
                        title = details.title,
                        description = details.description,
                        contactName = details.contactName,
                        contactPhone = details.contactPhone,
                        updatedByMemberId = editor.id,
                        updatedAt = now,
                        revision = row.revision + 1,
                    )
                bookings.save(saved)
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
                val row = bookings.findForUpdate(tenantId, bookingId)?.takeUnless { it.isCancelled } ?: return@transaction false

                bookings.save(row.cancel(cancelledBy.id, clock.instant()))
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
}
