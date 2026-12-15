package app.bookaspace.fbs.testing

import kotlin.test.assertEquals

/** That this many bookings are stored, so a booking that is meant to be gone, or to be there, is. */
suspend fun DatabaseFbsApiFactory.assertStoredBookings(expected: Int) = assertEquals(expected, storedBookingCount())
