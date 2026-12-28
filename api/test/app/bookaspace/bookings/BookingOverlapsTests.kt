package app.bookaspace.bookings

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class BookingOverlapsTests {
    private val nine = Instant.parse("2026-10-05T01:00:00Z")
    private val tenant = UUID.randomUUID()
    private val member = UUID.randomUUID()
    private val facilities = mapOf("Field" to UUID.randomUUID(), "Gym" to UUID.randomUUID())

    private fun at(facility: String, fromHour: Int, toHour: Int) =
        Booking(
            id = UUID.randomUUID(),
            tenantId = tenant,
            facilityId = facilities.getValue(facility),
            startsAt = nine.plusSeconds((fromHour - 9) * 3600L),
            endsAt = nine.plusSeconds((toHour - 9) * 3600L),
            title = "Design review",
            bookedByMemberId = member,
        )

    private fun overlap(a: Booking, b: Booking) = a.overlaps(b.facilityId, b.startsAt, b.endsAt)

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
        assertEquals(clash, overlap(at("Field", aFrom, aTo), at("Field", bFrom, bTo)))
    }

    @Test
    fun `Different facilities never clash`() {
        assertEquals(false, overlap(at("Field", 9, 11), at("Gym", 9, 11)))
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
