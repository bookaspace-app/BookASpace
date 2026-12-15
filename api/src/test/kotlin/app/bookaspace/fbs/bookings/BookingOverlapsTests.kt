package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.entities.Booking
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class BookingOverlapsTests {
    private val nine = OffsetDateTime.of(2026, 10, 5, 9, 0, 0, 0, ZoneOffset.ofHours(8))

    private fun at(facility: String, fromHour: Int, toHour: Int, id: UUID? = null) =
        Booking(
            id = id ?: UUID.randomUUID(),
            facilityName = facility,
            startDateTime = nine.plusHours((fromHour - 9).toLong()),
            endDateTime = nine.plusHours((toHour - 9).toLong()),
        )

    @ParameterizedTest
    @CsvSource(
        "9,11,10,12,true", // Overlapping at one end
        "10,12,9,11,true", // ...and the other
        "9,13,10,11,true", // One inside the other
        "10,11,9,13,true",
        "9,11,9,11,true", // The same time
        "9,10,10,11,false", // One ends as the next starts
        "10,11,9,10,false",
        "9,10,11,12,false", // Apart
    )
    fun `Bookings of a facility clash when they share any time`(aFrom: Int, aTo: Int, bFrom: Int, bTo: Int, clash: Boolean) {
        assertEquals(clash, BookingOverlaps.overlap(at("Field", aFrom, aTo), at("Field", bFrom, bTo)))
    }

    @Test
    fun `Different facilities never clash`() {
        assertEquals(false, BookingOverlaps.overlap(at("Field", 9, 11), at("Gym", 9, 11)))
    }

    @Test
    fun `A booking that clashes with an existing one names it`() {
        val existing = at("Field", 9, 11)

        val conflicts = BookingOverlaps.find(listOf(at("Field", 10, 12)), listOf(existing, at("Gym", 10, 12)))

        assertEquals(listOf(BookingConflict(0, existing.id, null)), conflicts)
    }

    @Test
    fun `Bookings in the same list clash with the earlier one`() {
        val conflicts = BookingOverlaps.find(listOf(at("Field", 9, 11), at("Field", 10, 12)), emptyList())

        assertEquals(listOf(BookingConflict(1, null, 0)), conflicts)
    }

    @Test
    fun `A clash with an existing booking is reported in preference to one in the list`() {
        val existing = at("Field", 10, 11)

        val conflicts = BookingOverlaps.find(listOf(at("Field", 9, 11), at("Field", 10, 12)), listOf(existing))

        // Both clash with the existing booking, and the second also with the first
        assertEquals(listOf(BookingConflict(0, existing.id, null), BookingConflict(1, existing.id, null)), conflicts.sortedBy { it.index })
    }

    @Test
    fun `Every clash is reported not just the first`() {
        val conflicts = BookingOverlaps.find(listOf(at("Field", 9, 10), at("Field", 9, 10), at("Gym", 9, 10), at("Gym", 9, 10)), emptyList())

        assertEquals(setOf(1, 3), conflicts.map { it.index }.toSet())
        assertEquals(2, conflicts.size)
    }

    @Test
    fun `Bookings that do not clash have no conflicts`() {
        val conflicts = BookingOverlaps.find(listOf(at("Field", 9, 10), at("Field", 10, 11)), listOf(at("Field", 11, 12)))

        assertTrue(conflicts.isEmpty())
    }
}
