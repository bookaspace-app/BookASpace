package app.bookaspace.notifications

import app.bookaspace.outbox.BookingChange
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * A booking as it is told, with its times in the tenant's time zone.
 *
 * @property category The category the facility is in, told along with its name.
 */
data class BookingSummary(val id: UUID, val facility: String, val start: OffsetDateTime, val end: OffsetDateTime, val category: String? = null)

data class Person(val team: String?, val name: String, val phone: String?)

/** The text of the Telegram message about a booking change, which is sent as HTML. */
object TelegramBookingMessages {
    /** Telegram allows 4096 characters. The rest is left for what is added to a message that is cut short. */
    const val MAX_LENGTH = 4000

    /** `"f"` with the invariant culture: `Saturday, 03 October 2026 08:00`. English names whatever the server's language is. */
    private val timeFormat = DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy HH:mm", Locale.ENGLISH)

    /**
     * @param bookings One for a single booking, or those made together.
     * @param actor Who made, changed or cancelled them.
     * @param batchId What the bookings made together have in common, to refer to them by.
     */
    fun build(
        change: BookingChange,
        bookings: List<BookingSummary>,
        title: String?,
        description: String?,
        contactName: String?,
        contactPhone: String?,
        actor: Person,
        previousStart: OffsetDateTime? = null,
        previousEnd: OffsetDateTime? = null,
        batchId: UUID? = null,
    ): String {
        val verb =
            when (change) {
                BookingChange.Created -> "CREATED"
                BookingChange.Updated -> "UPDATED"
                else -> "CANCELLED"
            }
        val by =
            when (change) {
                BookingChange.Created -> "Booked by"
                BookingChange.Updated -> "Updated by"
                else -> "Cancelled by"
            }

        val footer = StringBuilder()
        footer.append("\nContact: ${encode(contactName)}, ${encode(contactPhone)}")
        footer.append("\n$by: ${encode(actor.team)} / ${encode(actor.name)}, ${encode(actor.phone)}")
        if (!description.isNullOrBlank()) {
            footer.append("\n${encode(description)}")
        }

        if (bookings.size == 1) {
            val booking = bookings[0]
            val previously = if (previousStart == null || previousEnd == null) "" else "\nWas: ${format(previousStart)} – ${format(previousEnd)}"

            return "<b>$verb</b> · ${facilityOf(booking)}\n${encode(title)}\n${format(booking.start)} – ${format(booking.end)}$previously$footer\nRef: ${booking.id}"
        }

        val header = "<b>$verb</b> · <b>${bookings.size} bookings</b>\n${encode(title)}"
        val reference = if (batchId != null) "\nRef: $batchId" else ""

        val budget = MAX_LENGTH - header.length - footer.length - reference.length - 40
        val lines = StringBuilder()
        var listed = 0
        for (booking in bookings) {
            val line = "\n• ${facilityOf(booking)} · ${format(booking.start)} – ${format(booking.end)} (${shortRef(booking.id)})"
            if (lines.length + line.length > budget) {
                break
            }

            lines.append(line)
            listed++
        }

        if (listed < bookings.size) {
            lines.append("\n…and ${bookings.size - listed} more")
        }

        return header + lines + footer + reference
    }

    private fun facilityOf(booking: BookingSummary): String =
        if (booking.category.isNullOrBlank()) "<b>${encode(booking.facility)}</b>" else "<b>${encode(booking.facility)}</b> (${encode(booking.category)})"

    /** Spelled out, the same wherever the server is, and in the time zone it is given. */
    private fun format(time: OffsetDateTime): String = timeFormat.format(time)

    private fun shortRef(id: UUID): String = id.toString().replace("-", "").substring(0, 8)

    private fun encode(text: String?): String = HtmlEncoding.encode(text ?: "")
}

/**
 * `WebUtility.HtmlEncode` of .NET, which is not quite what an HTML encoder usually does: it also turns the Latin-1 characters from U+00A0 to U+00FF,
 * and every character outside the basic plane, into numeric entities.
 */
internal object HtmlEncoding {
    fun encode(value: String): String {
        val out = StringBuilder(value.length + 16)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch <= '>') {
                when (ch) {
                    '<' -> out.append("&lt;")
                    '>' -> out.append("&gt;")
                    '"' -> out.append("&quot;")
                    '\'' -> out.append("&#39;")
                    '&' -> out.append("&amp;")
                    else -> out.append(ch)
                }
            } else if (ch.code in 160..255) {
                out.append("&#").append(ch.code).append(';')
            } else if (Character.isSurrogate(ch)) {
                if (Character.isHighSurrogate(ch) && i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                    out.append("&#").append(Character.toCodePoint(ch, value[i + 1])).append(';')
                    i++
                } else {
                    // A lone surrogate is not text: .NET writes the replacement character
                    out.append('�')
                }
            } else {
                out.append(ch)
            }

            i++
        }

        return out.toString()
    }
}
