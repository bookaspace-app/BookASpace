package app.bookaspace.bookings

import java.util.UUID

/**
 * A booking that can't be made because the facility is already booked at that time.
 *
 * @property index Which of the bookings being made it is.
 * @property withBookingId The booking it clashes with, if that was there already.
 * @property withEarlierIndex The earlier booking in the same list it clashes with, if not.
 */
data class BookingConflict(val index: Int, val withBookingId: UUID?, val withEarlierIndex: Int?)

/** What counts as a clash among bookings that are about to be made. */
object BookingOverlaps {
    /**
     * Every one of [bookings] that clashes with a booking that is there already, or failing that with an earlier one in the list. Bookings of the same
     * facility that only touch, one ending as the next starts, don't clash.
     */
    fun find(bookings: List<Booking>, existing: List<Booking>): List<BookingConflict> {
        val conflicts = mutableListOf<BookingConflict>()
        for ((i, booking) in bookings.withIndex()) {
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
