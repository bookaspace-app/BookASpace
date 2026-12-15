package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.entities.Booking
import java.util.UUID

/**
 * Where bookings are kept, and the rules for keeping them: a facility is never booked twice at the
 * same time, and bookings made together are made all or not at all.
 */
interface BookingService {
    /** Every booking. The bookings are shared, so they must not be modified. */
    suspend fun list(): List<Booking>

    /** A booking that can be changed without affecting anyone else's view of it, if there is one. */
    suspend fun find(id: UUID): Booking?

    /** Whether the booking's details can be stored, which not every store can do for any length. */
    fun canStore(booking: Booking): Boolean

    /**
     * Makes every one of the bookings, unless any would clash with a booking that is already there or
     * with an earlier one in the list, in which case it makes none. Gives each booking its ID.
     */
    suspend fun create(bookings: List<Booking>): CreateResult

    /**
     * Saves a booking's new details. With [checkForClash], as when its time changed, it isn't saved if it would clash with another booking.
     *
     * @param updated The booking with its new details.
     * @param updatedByPhone Who is changing it. A store that keeps who made the booking never changes that, and records this as who last changed it.
     */
    suspend fun update(updated: Booking, updatedByPhone: String, checkForClash: Boolean): UpdateResult

    /** @param cancelledByPhone Who is cancelling it, which a store that keeps cancelled bookings records. */
    suspend fun delete(id: UUID, cancelledByPhone: String)
}

/**
 * A booking that can't be made because the facility is already booked at that time.
 *
 * @property index Which of the bookings being made it is.
 * @property withBookingId The booking it clashes with, if that was there already.
 * @property withEarlierIndex The earlier booking in the same list it clashes with, if not.
 */
data class BookingConflict(val index: Int, val withBookingId: UUID?, val withEarlierIndex: Int?)

class CreateResult(val conflicts: List<BookingConflict>) {
    val succeeded: Boolean get() = conflicts.isEmpty()
}

/**
 * @property updated The booking as saved, or null if it wasn't.
 * @property clashesWith The booking that stopped it being saved.
 */
data class UpdateResult(val updated: Booking?, val clashesWith: UUID?)
