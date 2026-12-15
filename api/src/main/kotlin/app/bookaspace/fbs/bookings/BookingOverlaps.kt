package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.entities.Booking

/** What counts as a clash, the same whichever store the bookings are in. */
object BookingOverlaps {
    /** Whether the bookings are of the same facility and share any time. Touching ends don't. */
    fun overlap(a: Booking, b: Booking): Boolean {
        val aStart = a.startDateTime
        val aEnd = a.endDateTime
        val bStart = b.startDateTime
        val bEnd = b.endDateTime
        // A comparison with nothing is false, as C#'s lifted operators on nullable values are
        return a.facilityName == b.facilityName &&
            aStart != null && bEnd != null && aStart.isBefore(bEnd) &&
            aEnd != null && bStart != null && aEnd.isAfter(bStart)
    }

    /**
     * Every one of [bookings] that clashes with a booking that is there already, or
     * failing that with an earlier one in the list.
     */
    fun find(bookings: List<Booking>, existing: Iterable<Booking>): List<BookingConflict> {
        val existingBookings = existing as? Collection<Booking> ?: existing.toList()
        val conflicts = mutableListOf<BookingConflict>()
        for (i in bookings.indices) {
            val booking = bookings[i]

            val overlapping = existingBookings.firstOrNull { overlap(it, booking) }
            if (overlapping != null) {
                conflicts += BookingConflict(i, overlapping.id, null)
                continue
            }

            val earlier = findIndex(bookings, i, booking)
            if (earlier >= 0) conflicts += BookingConflict(i, null, earlier)
        }

        return conflicts
    }

    private fun findIndex(bookings: List<Booking>, before: Int, booking: Booking): Int {
        for (i in 0 until before) {
            if (overlap(bookings[i], booking)) return i
        }

        return -1
    }
}
