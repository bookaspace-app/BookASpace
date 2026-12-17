package app.bookaspace.notifications

import app.bookaspace.outbox.BookingChange
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TelegramBookingMessagesTests {
    private val singapore = ZoneOffset.ofHours(8)
    private val booker = Person("Design team", "Sam Lee", "6591234567")

    private fun at(day: Int, hour: Int): OffsetDateTime = OffsetDateTime.of(2026, 10, day, hour, 0, 0, 0, singapore)

    private fun summary(facility: String = "Field", day: Int = 3, id: UUID? = null) = BookingSummary(id ?: UUID.randomUUID(), facility, at(day, 8), at(day, 10))

    @Test
    fun `A single booking says what who and when in the time it is given`() {
        val id = UUID.randomUUID()

        val text =
            TelegramBookingMessages.build(BookingChange.Created, listOf(summary(id = id)), "Team workshop", "Bring water", "Jo Park", "6598765432", booker)

        assertEquals(
            "<b>CREATED</b> · <b>Field</b>\nTeam workshop\nSaturday, 03 October 2026 08:00 – Saturday, 03 October 2026 10:00\nContact: Jo Park, 6598765432\nBooked by: Design team / Sam Lee, 6591234567\nBring water\nRef: $id",
            text,
        )
    }

    @Test
    fun `The category of the facility is told along with its name`() {
        val single =
            TelegramBookingMessages.build(BookingChange.Created, listOf(summary().copy(category = "Outdoor")), "Team workshop", null, "Jo Park", "6598765432", booker)
        val several =
            TelegramBookingMessages.build(
                BookingChange.Created,
                listOf(summary().copy(category = "Outdoor"), summary(facility = "Hall").copy(category = "R&D")),
                "Team workshop",
                null,
                "Jo Park",
                "6598765432",
                booker,
            )

        assertTrue(single.startsWith("<b>CREATED</b> · <b>Field</b> (Outdoor)\n"))
        assertTrue(several.contains("\n• <b>Field</b> (Outdoor) · "))
        assertTrue(several.contains("\n• <b>Hall</b> (R&amp;D) · "))
    }

    @Test
    fun `What people typed cannot break the message`() {
        val text =
            TelegramBookingMessages.build(
                BookingChange.Created,
                listOf(summary(facility = "R&D <Hall>")),
                "<b>Bold</b> & more",
                "1 < 2 && 3 > 2",
                "<i>Jo</i>",
                "1",
                Person("A&B", "<Name>", "1"),
            )

        assertFalse(text.contains("<Hall>"))
        assertFalse(text.contains("<Name>"))
        assertFalse(text.contains("<i>Jo"))
        assertTrue(text.contains("R&amp;D &lt;Hall&gt;"))
        assertTrue(text.contains("&lt;b&gt;Bold&lt;/b&gt; &amp; more"))
        assertTrue(text.contains("A&amp;B / &lt;Name&gt;"))
    }

    @Test
    fun `An update says where it was and who changed it`() {
        val text =
            TelegramBookingMessages.build(
                BookingChange.Updated,
                listOf(summary(day = 4)),
                "Team workshop",
                null,
                "Jo Park",
                "6598765432",
                Person("Support team", "Alex Colleague", "6591000002"),
                previousStart = at(3, 8),
                previousEnd = at(3, 10),
            )

        assertTrue(text.startsWith("<b>UPDATED</b> · <b>Field</b>"))
        assertTrue(text.contains("\nWas: Saturday, 03 October 2026 08:00 – Saturday, 03 October 2026 10:00"))
        assertTrue(text.contains("Updated by: Support team / Alex Colleague, 6591000002"))
    }

    @Test
    fun `An update that did not move it has no was`() {
        val text = TelegramBookingMessages.build(BookingChange.Updated, listOf(summary()), "x", null, null, null, booker)

        assertFalse(text.contains("Was:"))
    }

    @Test
    fun `A cancellation says who cancelled it`() {
        val text =
            TelegramBookingMessages.build(
                BookingChange.Cancelled,
                listOf(summary()),
                "Team workshop",
                null,
                null,
                null,
                Person("Support team", "Alex Colleague", "6591000002"),
            )

        assertTrue(text.startsWith("<b>CANCELLED</b> · <b>Field</b>"))
        assertTrue(text.contains("Cancelled by: Support team / Alex Colleague, 6591000002"))
    }

    @Test
    fun `A blank description leaves no empty line`() {
        val text = TelegramBookingMessages.build(BookingChange.Created, listOf(summary()), "x", "  ", "Jo", "1", booker)

        val lines = text.split('\n')
        assertTrue(lines.all { it.isNotEmpty() })
        assertTrue(lines.last().startsWith("Ref: "))
        assertTrue(lines[lines.size - 2].startsWith("Booked by: "))
    }

    @Test
    fun `Bookings made together are listed in one message with short references`() {
        val batch = UUID.randomUUID()
        val bookings = listOf(summary("Eiger", 3), summary("Field", 4), summary("Field", 5))

        val text = TelegramBookingMessages.build(BookingChange.Created, bookings, "Offsite", null, "Jo", "1", booker, batchId = batch)

        assertTrue(text.startsWith("<b>CREATED</b> · <b>3 bookings</b>\nOffsite"))
        for (booking in bookings) {
            assertTrue(text.contains("<b>${booking.facility}</b>"))
            assertTrue(text.contains("(${booking.id.toString().replace("-", "").substring(0, 8)})"))
        }

        assertTrue(text.contains("Booked by: Design team / Sam Lee, 6591234567"))
        assertTrue(text.endsWith("Ref: $batch"))
    }

    @Test
    fun `A very large batch is cut short rather than refused by Telegram`() {
        val bookings = (0 until 50).map { i -> summary("A facility with quite a long name indeed", 1 + i % 28) }

        val text =
            TelegramBookingMessages.build(
                BookingChange.Created,
                bookings,
                "c".repeat(100),
                "d".repeat(1500),
                "Jo",
                "1",
                booker,
                batchId = UUID.randomUUID(),
            )

        assertTrue(text.length <= TelegramBookingMessages.MAX_LENGTH)
        assertTrue(text.contains("50 bookings"))
        assertTrue(text.contains("…and "))
        assertTrue(text.contains(bookings[0].id.toString().replace("-", "").substring(0, 8)))
        // Who, and what to refer to it by, are still there
        assertTrue(text.contains("Booked by: Design team / Sam Lee"))
        assertTrue(text.contains("Ref: "))
    }

    @Test
    fun `Times are spelled out the same whatever language the server is in`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("fr-FR"))

            val text = TelegramBookingMessages.build(BookingChange.Created, listOf(summary()), "x", null, null, null, booker)

            assertTrue(text.contains("Saturday, 03 October 2026 08:00"))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `Text is encoded as dotnet encodes it`() {
        // WebUtility.HtmlEncode: Latin-1 characters and those outside the basic plane become numeric entities, and a quote and an apostrophe are encoded
        assertEquals("caf&#233; &quot;x&quot; it&#39;s &#128512; &#160;", HtmlEncoding.encode("caf\u00E9 \"x\" it's \uD83D\uDE00 \u00A0"))
        assertEquals("plain – text &#183; •", HtmlEncoding.encode("plain – text · •"))
    }
}
