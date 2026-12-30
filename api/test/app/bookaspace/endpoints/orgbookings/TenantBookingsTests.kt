package app.bookaspace.endpoints.orgbookings

import app.bookaspace.bookings.Booking
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.testing.ClerkApiFactory
import app.bookaspace.testing.TestOrg
import app.bookaspace.testing.assertStatus
import app.bookaspace.testing.deleteIt
import app.bookaspace.testing.json
import app.bookaspace.testing.postJson
import app.bookaspace.testing.putJson
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance

/** Booking, changing and cancelling in an organisation, and looking at what has been booked. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TenantBookingsTests {
    private val factory = ClerkApiFactory()

    @AfterAll
    fun close() = factory.close()

    private val singapore = ZoneOffset.ofHours(8)

    /** A time in Singapore, a number of days from now, on the hour or the half hour. */
    private fun at(daysAhead: Int, hour: Int, minute: Int = 0): OffsetDateTime {
        val day = Instant.now().atZone(ZoneId.of("Asia/Singapore")).toLocalDate().plusDays(daysAhead.toLong())
        return day.atStartOfDay().plusHours(hour.toLong()).plusMinutes(minute.toLong()).atOffset(singapore)
    }

    /** `ToString("O")`: always seven digits of fraction. */
    private fun o(time: OffsetDateTime): String = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSSxxx").format(time)

    private fun enc(time: OffsetDateTime): String = URLEncoder.encode(o(time), Charsets.UTF_8)

    private fun slot(facilityId: UUID, start: OffsetDateTime, end: OffsetDateTime): JsonObject =
        buildJsonObject {
            put("facilityId", facilityId.toString())
            put("startDateTime", o(start))
            put("endDateTime", o(end))
        }

    private fun book(
        facilityId: UUID,
        start: OffsetDateTime,
        end: OffsetDateTime,
        title: String? = "Lesson",
        description: String? = null,
        contactName: String? = null,
        contactPhone: String? = null,
    ): String = make(title, description, contactName, contactPhone, listOf(slot(facilityId, start, end)))

    private fun make(title: String?, description: String? = null, contactName: String? = null, contactPhone: String? = null, slots: List<JsonObject>): String =
        buildJsonObject {
            put("title", title)
            put("description", description)
            put("contactName", contactName)
            put("contactPhone", contactPhone)
            put("slots", buildJsonArray { slots.forEach { add(it) } })
        }.toString()

    private fun change(
        title: String? = null,
        description: String? = null,
        contactName: String? = null,
        contactPhone: String? = null,
        start: OffsetDateTime? = null,
        end: OffsetDateTime? = null,
    ): String =
        buildJsonObject {
            put("title", title)
            if (description != null) put("description", description)
            if (contactName != null) put("contactName", contactName)
            if (contactPhone != null) put("contactPhone", contactPhone)
            if (start != null) put("startDateTime", o(start))
            if (end != null) put("endDateTime", o(end))
        }.toString()

    private suspend fun bookAsync(client: HttpClient, slug: String, facilityId: UUID, start: OffsetDateTime, end: OffsetDateTime, title: String = "Lesson"): UUID {
        val response = client.postJson("/t/$slug/bookings", book(facilityId, start, end, title))
        response.assertStatus(HttpStatusCode.Created)
        return UUID.fromString(response.json().jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
    }

    private suspend fun stored(org: TestOrg, id: UUID): Booking = factory.repos.bookings.find(org.tenantId, id)!!

    /** Every booking made in the organisation, cancelled or not. */
    private suspend fun count(org: TestOrg): Long = factory.repos.bookings.countCreatedSince(org.tenantId, Instant.EPOCH)

    private suspend fun telegramMessages(org: TestOrg) = factory.repos.outbox.forTenant(org.tenantId).filter { it.type == "telegram.booking" }

    private fun JsonElement.str(name: String): String? = jsonObject.getValue(name).let { if (it is JsonNull) null else it.jsonPrimitive.content }

    private fun JsonElement.guid(name: String): UUID = UUID.fromString(jsonObject.getValue(name).jsonPrimitive.content)

    private suspend fun HttpResponse.ids(): List<UUID> = json().jsonArray.map { it.guid("id") }

    private suspend fun HttpResponse.text(): String = bodyAsText()

    /** The seeded first member of the organisation, who made nothing. */
    private suspend fun firstMemberId(org: TestOrg): UUID = factory.repos.members.ofTenant(org.tenantId).first().id

    @Test
    fun `A member books a facility and it is kept with who made it and who to contact`() = runBlocking {
        val org = factory.createOrg()
        val team = org.addTeam("Design")
        val facility = org.addFacility("Hall")
        val (client, memberId) = org.addMember("Sam Booker", teamId = team)

        val response = client.postJson("/t/${org.slug}/bookings", book(facility, at(3, 9), at(3, 11), " Lesson ", "Room 2", "Pat Contact", "+65 9123 4567"))

        response.assertStatus(HttpStatusCode.Created)
        val booking = response.json().jsonArray.single()
        assertEquals("Hall", booking.str("facilityName"))
        assertEquals("Lesson", booking.str("title"))
        assertEquals("Sam Booker", booking.jsonObject.getValue("bookedBy").str("displayName"))
        assertTrue(booking.jsonObject.getValue("canManage").jsonPrimitive.boolean)
        val start = OffsetDateTime.parse(booking.str("startDateTime"))
        assertEquals(at(3, 9).toInstant(), start.toInstant())
        assertEquals(singapore, start.offset)
        val stored = stored(org, booking.guid("id"))
        assertEquals(memberId, stored.bookedByMemberId)
        assertEquals(team, stored.teamId)
        assertEquals("Pat Contact", stored.contactName)
        assertEquals("+65 9123 4567", stored.contactPhone)
        assertEquals("Room 2", stored.description)
        assertEquals(1, stored.revision)
        // Whoever else is told is told through the outbox, in the same transaction
        val message = telegramMessages(org).first()
        assertTrue(message.payloadText.contains(stored.id.toString()))
    }

    @Test
    fun `Several slots are booked together or not at all`(): Unit = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val gym = org.addFacility("Gym")
        val (client, _) = org.addMember()
        val taken = bookAsync(org.admin, org.slug, gym, at(4, 10), at(4, 12))

        val clash = client.postJson(
            "/t/${org.slug}/bookings",
            make("Circuit", slots = listOf(slot(hall, at(4, 9), at(4, 10)), slot(gym, at(4, 11), at(4, 13)), slot(hall, at(4, 9, 30), at(4, 10, 30)))),
        )

        clash.assertStatus(HttpStatusCode.Conflict)
        val body = clash.text()
        assertTrue(body.contains("slots[1]") && body.contains(taken.toString()))
        assertTrue(body.contains("slots[2]") && body.contains("slot 1"))
        assertEquals(1, count(org))

        val together = client.postJson(
            "/t/${org.slug}/bookings",
            make("Circuit", slots = listOf(slot(hall, at(4, 9), at(4, 10)), slot(gym, at(4, 12), at(4, 13)), slot(hall, at(5, 9), at(5, 10)))),
        )
        together.assertStatus(HttpStatusCode.Created)
        assertEquals(4, count(org))
        val batches = factory.repos.bookings.active(org.tenantId, Instant.EPOCH, Instant.parse("2100-01-01T00:00:00Z")).filter { it.title == "Circuit" }.map { it.batchId }
        assertEquals(1, batches.distinct().size)
        assertNotNull(batches[0])
    }

    @Test
    fun `A booking that starts as another ends does not clash`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        bookAsync(org.admin, org.slug, hall, at(2, 9), at(2, 10))

        bookAsync(org.admin, org.slug, hall, at(2, 10), at(2, 11))
        bookAsync(org.admin, org.slug, hall, at(2, 8), at(2, 9))

        assertEquals(3, count(org))
        org.admin.postJson("/t/${org.slug}/bookings", book(hall, at(2, 9, 30), at(2, 10, 30))).assertStatus(HttpStatusCode.Conflict)
    }

    @Test
    fun `Members booking the same time at once get it once`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val members = (0 until 8).map { org.addMember("Member $it").first }

        // Really at the same time: each request is its own coroutine on a pool of threads
        val statuses = coroutineScope {
            members.map { m -> async(Dispatchers.IO) { m.postJson("/t/${org.slug}/bookings", book(hall, at(6, 9), at(6, 10))).status } }.awaitAll()
        }

        assertEquals(1, statuses.count { it == HttpStatusCode.Created })
        assertEquals(7, statuses.count { it == HttpStatusCode.Conflict })
        assertEquals(1, count(org))
    }

    @Test
    fun `Times that are in the past backwards or off the slot are refused`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")

        val past = org.admin.postJson("/t/${org.slug}/bookings", book(hall, at(-1, 9), at(-1, 10)))
        val backwards = org.admin.postJson("/t/${org.slug}/bookings", book(hall, at(3, 10), at(3, 9)))
        val off = org.admin.postJson("/t/${org.slug}/bookings", book(hall, at(3, 9, 10), at(3, 10)))

        past.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(past.text().contains("start-past"))
        backwards.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(backwards.text().contains("end-before-start"))
        off.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(off.text().contains("not-on-slot"))
        assertEquals(0, count(org))
    }

    @Test
    fun `Slots are the organisations length and are worked out in its time zone`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        org.admin.putJson(
            "/t/${org.slug}/settings",
            """{"name":"Test","timeZone":"Asia/Kolkata","defaultCountryCode":"91","slotMinutes":60,"requireApproval":true}""",
        ).assertStatus(HttpStatusCode.OK)
        val ist = ZoneOffset.ofHoursMinutes(5, 30)
        val tomorrow = Instant.now().atZone(ZoneId.of("Asia/Kolkata")).toLocalDate().plusDays(3)
        val nine = tomorrow.atStartOfDay().plusHours(9).atOffset(ist)

        // On the hour in Kolkata, though half past in UTC
        val onTheHour = org.admin.postJson("/t/${org.slug}/bookings", book(hall, nine, nine.plusHours(1)))
        // On the hour in UTC, but not in Kolkata, and half an hour long
        val utcHour = nine.plusMinutes(30)
        val offTheHour = org.admin.postJson("/t/${org.slug}/bookings", book(hall, utcHour.withOffsetSameInstant(ZoneOffset.UTC), utcHour.withOffsetSameInstant(ZoneOffset.UTC).plusHours(1)))
        val halfHour = org.admin.postJson("/t/${org.slug}/bookings", book(hall, nine.plusHours(2), nine.plusHours(2).plusMinutes(30)))

        onTheHour.assertStatus(HttpStatusCode.Created)
        offTheHour.assertStatus(HttpStatusCode.BadRequest)
        halfHour.assertStatus(HttpStatusCode.BadRequest)
        assertEquals(1, count(org))
    }

    @Test
    fun `What is written on a booking is checked`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        fun makeBody(title: String?, description: String? = null, contactName: String? = null, contactPhone: String? = null, slots: Int = 1) =
            make(title, description, contactName, contactPhone, (0 until slots).map { slot(hall, at(10 + it, 9), at(10 + it, 10)) })

        val responses = listOf(
            org.admin.postJson("/t/${org.slug}/bookings", makeBody(null)),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("  ")),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("x".repeat(101))),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("Fine", "x".repeat(2001))),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("Fine", contactName = "x".repeat(201))),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("Fine", contactPhone = "1".repeat(33))),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("Fine", slots = 0)),
            org.admin.postJson("/t/${org.slug}/bookings", makeBody("Fine", slots = 51)),
        )

        assertEquals(listOf(HttpStatusCode.BadRequest), responses.map { it.status }.distinct())
        assertEquals(0, count(org))
        org.admin.postJson("/t/${org.slug}/bookings", makeBody("Fine", slots = 50)).assertStatus(HttpStatusCode.Created)
    }

    @Test
    fun `What a member can book depends on their team and admins can book anything`() = runBlocking {
        val org = factory.createOrg()
        val design = org.addTeam("Design")
        val sales = org.addTeam("Sales")
        val open = org.addFacility("Open", availableToAll = true)
        val designOnly = org.addFacility("Design only", false, design)
        val (inDesign, _) = org.addMember("Designer", teamId = design)
        val (inSales, _) = org.addMember("Seller", teamId = sales)
        val (noTeam, _) = org.addMember("No team")

        suspend fun tryBooking(client: HttpClient, facility: UUID, day: Int) = client.postJson("/t/${org.slug}/bookings", book(facility, at(day, 9), at(day, 10)))

        tryBooking(inDesign, designOnly, 3).assertStatus(HttpStatusCode.Created)
        val otherTeam = tryBooking(inSales, designOnly, 4)
        otherTeam.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(otherTeam.text().contains("facility-forbidden"))
        tryBooking(noTeam, designOnly, 4).assertStatus(HttpStatusCode.BadRequest)
        tryBooking(noTeam, open, 4).assertStatus(HttpStatusCode.Created)
        tryBooking(org.admin, designOnly, 5).assertStatus(HttpStatusCode.Created)

        suspend fun listed(c: HttpClient): Set<String?> = c.get("/t/${org.slug}/facilities/bookable").json().jsonArray.map { it.str("name") }.toSet()
        assertEquals(setOf<String?>("Design only", "Open"), listed(inDesign))
        assertEquals(setOf<String?>("Open"), listed(inSales))
        assertEquals(setOf<String?>("Open"), listed(noTeam))
        assertEquals(setOf<String?>("Design only", "Open"), listed(org.admin))
    }

    @Test
    fun `A facility of another organisation cannot be booked or seen`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirs = other.addFacility("Theirs")
        val theirBooking = bookAsync(other.admin, other.slug, theirs, at(3, 9), at(3, 10))

        val response = org.admin.postJson("/t/${org.slug}/bookings", book(theirs, at(3, 9), at(3, 10)))
        val listed = org.admin.get("/t/${org.slug}/bookings?from=${enc(at(0, 0))}&to=${enc(at(30, 0))}").json()

        response.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(response.text().contains("facility-unknown"))
        assertEquals(0, count(org))
        assertEquals(0, listed.jsonArray.size)
        org.admin.get("/t/${org.slug}/bookings/$theirBooking").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `Bookings are listed for a window earliest first and only those that share time with it`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val gym = org.addFacility("Gym")
        val (member, memberId) = org.addMember("Member")
        val before = bookAsync(org.admin, org.slug, hall, at(2, 9), at(2, 10), "Before")
        val starts = bookAsync(member, org.slug, hall, at(4, 9), at(4, 11), "Starts inside")
        val overlaps = bookAsync(org.admin, org.slug, gym, at(3, 22), at(4, 10), "Runs into it")
        val inside = bookAsync(member, org.slug, gym, at(5, 9), at(5, 10), "Inside")
        val after = bookAsync(org.admin, org.slug, hall, at(9, 9), at(9, 10), "After")
        val cancelled = bookAsync(org.admin, org.slug, hall, at(5, 12), at(5, 13), "Cancelled")
        org.admin.deleteIt("/t/${org.slug}/bookings/$cancelled").assertStatus(HttpStatusCode.NoContent)

        fun window(from: OffsetDateTime, to: OffsetDateTime, more: String = "") = "/t/${org.slug}/bookings?from=${enc(from)}&to=${enc(to)}$more"
        suspend fun idsOf(url: String): List<UUID> = member.get(url).ids()

        // From the evening before the third day, to the sixth, so that one is running when it starts
        val window = window(at(3, 23), at(6, 0))
        val ids = idsOf(window)
        assertEquals(setOf(overlaps, starts, inside), ids.toSet())
        assertEquals(overlaps, ids[0])
        assertEquals(starts, ids[1])
        assertEquals(inside, ids[2])
        assertEquals(setOf(starts), idsOf(window(at(3, 23), at(6, 0), "&facilityId=$hall")).toSet())
        assertEquals(setOf(starts, inside), idsOf(window(at(3, 23), at(6, 0), "&mine=true")).toSet())
        assertEquals(setOf(starts, inside), idsOf(window(at(3, 23), at(6, 0), "&bookedBy=$memberId")).toSet())
        // One that ends as the window starts is not in it
        assertTrue(idsOf(window(at(2, 10), at(2, 11))).isEmpty())
        assertFalse(idsOf(window(at(0, 0), at(30, 0))).contains(cancelled))
        assertEquals(setOf(before, overlaps, starts, inside, after), idsOf(window(at(0, 0), at(30, 0))).toSet())
    }

    @Test
    fun `With no window every booking is listed and a window that is too large or backwards is refused`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val past = UUID.randomUUID()
        factory.repos.bookings.insert(
            Booking(
                id = past,
                tenantId = org.tenantId,
                facilityId = hall,
                startsAt = at(-20, 9).toInstant(),
                endsAt = at(-20, 10).toInstant(),
                title = "Past",
                bookedByMemberId = firstMemberId(org),
            ),
        )
        val soon = bookAsync(org.admin, org.slug, hall, at(5, 9), at(5, 10))
        val later = bookAsync(org.admin, org.slug, hall, at(60, 9), at(60, 10))
        val cancelled = bookAsync(org.admin, org.slug, hall, at(6, 9), at(6, 10))
        org.admin.deleteIt("/t/${org.slug}/bookings/$cancelled").assertStatus(HttpStatusCode.NoContent)

        val defaults = org.admin.get("/t/${org.slug}/bookings")
        val fromOnly = org.admin.get("/t/${org.slug}/bookings?from=${enc(at(0, 0))}")
        val tooLarge = org.admin.get("/t/${org.slug}/bookings?from=${enc(at(0, 0))}&to=${enc(at(94, 0))}")
        val backwards = org.admin.get("/t/${org.slug}/bookings?from=${enc(at(5, 0))}&to=${enc(at(4, 0))}")
        val justEnough = org.admin.get("/t/${org.slug}/bookings?from=${enc(at(0, 0))}&to=${enc(at(93, 0))}")

        val ids = defaults.ids()
        assertEquals(setOf(past, soon, later), ids.toSet())
        assertEquals(past, ids[0])
        assertEquals(soon, ids[1])
        assertEquals(later, ids[2])
        assertEquals(setOf(soon), fromOnly.ids().toSet())
        tooLarge.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(tooLarge.text().contains("window-too-large"))
        backwards.assertStatus(HttpStatusCode.BadRequest)
        justEnough.assertStatus(HttpStatusCode.OK)
        assertEquals(setOf(soon, later), justEnough.ids().toSet())
    }

    @Test
    fun `One booking is read by any member and a cancelled one is gone`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val (member, _) = org.addMember()
        val id = bookAsync(org.admin, org.slug, hall, at(3, 9), at(3, 10))

        val read = member.get("/t/${org.slug}/bookings/$id")
        org.admin.deleteIt("/t/${org.slug}/bookings/$id").assertStatus(HttpStatusCode.NoContent)

        read.assertStatus(HttpStatusCode.OK)
        assertFalse(read.json().jsonObject.getValue("canManage").jsonPrimitive.boolean)
        member.get("/t/${org.slug}/bookings/$id").assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `A booker changes what a booking says and when it is and who made it does not change`() = runBlocking {
        val org = factory.createOrg()
        val team = org.addTeam("Design")
        val hall = org.addFacility("Hall")
        val (booker, bookerId) = org.addMember("Booker", teamId = team)
        val (colleague, colleagueId) = org.addMember("Colleague", teamId = team)
        val id = bookAsync(booker, org.slug, hall, at(3, 9), at(3, 10))

        val byBooker = booker.putJson("/t/${org.slug}/bookings/$id", change("Changed", "Room 3", "New contact", "81234567", at(3, 10), at(3, 12)))
        byBooker.assertStatus(HttpStatusCode.OK)
        val first = stored(org, id)
        assertEquals("Changed", first.title)
        assertEquals("81234567", first.contactPhone)
        assertEquals(at(3, 10).toInstant(), first.startsAt)
        assertEquals(2, first.revision)
        assertEquals(bookerId, first.updatedByMemberId)

        // Someone in the same team can too, and it is still the booker's
        val byColleague = colleague.putJson("/t/${org.slug}/bookings/$id", change("By colleague"))
        byColleague.assertStatus(HttpStatusCode.OK)
        val second = stored(org, id)
        assertEquals(bookerId, second.bookedByMemberId)
        assertEquals(colleagueId, second.updatedByMemberId)
        assertEquals(at(3, 10).toInstant(), second.startsAt)
        assertEquals(hall, second.facilityId)
        assertEquals(3, second.revision)
        val body = byColleague.json()
        assertEquals("Booker", body.jsonObject.getValue("bookedBy").str("displayName"))
        assertEquals("Colleague", body.jsonObject.getValue("updatedBy").str("displayName"))
        // Both changes were told
        assertEquals(3, telegramMessages(org).size)
    }

    @Test
    fun `Only the booker their team and admins can change or cancel a booking`() = runBlocking {
        val org = factory.createOrg()
        val design = org.addTeam("Design")
        val sales = org.addTeam("Sales")
        val hall = org.addFacility("Hall")
        val (booker, _) = org.addMember("Booker", teamId = design)
        val (outsider, _) = org.addMember("Outsider", teamId = sales)
        val (noTeam, _) = org.addMember("No team")
        val id = bookAsync(booker, org.slug, hall, at(3, 9), at(3, 10))

        for (other in listOf(outsider, noTeam)) {
            val changed = other.putJson("/t/${org.slug}/bookings/$id", change("Not yours"))
            val cancel = other.deleteIt("/t/${org.slug}/bookings/$id")
            changed.assertStatus(HttpStatusCode.Forbidden)
            cancel.assertStatus(HttpStatusCode.Forbidden)
        }
        assertEquals("Lesson", stored(org, id).title)
        assertNull(stored(org, id).cancelledAt)
        org.admin.putJson("/t/${org.slug}/bookings/$id", change("By admin")).assertStatus(HttpStatusCode.OK)
        org.admin.deleteIt("/t/${org.slug}/bookings/$id").assertStatus(HttpStatusCode.NoContent)
    }

    @Test
    fun `Moving a booking onto another is refused and changes nothing`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val first = bookAsync(org.admin, org.slug, hall, at(3, 9), at(3, 10))
        val second = bookAsync(org.admin, org.slug, hall, at(3, 11), at(3, 12))

        val response = org.admin.putJson("/t/${org.slug}/bookings/$second", change("Moved", start = at(3, 9, 30), end = at(3, 10, 30)))

        response.assertStatus(HttpStatusCode.Conflict)
        assertTrue(response.text().contains(first.toString()))
        assertEquals(at(3, 11).toInstant(), stored(org, second).startsAt)
        assertEquals("Lesson", stored(org, second).title)
        // Nor can it move onto itself: a longer booking that overlaps only its own old time is fine
        org.admin.putJson("/t/${org.slug}/bookings/$second", change("Longer", start = at(3, 11), end = at(3, 13))).assertStatus(HttpStatusCode.OK)
    }

    @Test
    fun `A booking that is over cannot be moved and one underway can only have its end changed`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val local = Instant.now().atZone(ZoneId.of("Asia/Singapore"))
        val hour = OffsetDateTime.of(local.year, local.monthValue, local.dayOfMonth, local.hour, 0, 0, 0, singapore)
        val memberId = firstMemberId(org)
        suspend fun seed(start: OffsetDateTime, end: OffsetDateTime): UUID {
            val id = UUID.randomUUID()
            factory.repos.bookings.insert(
                Booking(id = id, tenantId = org.tenantId, facilityId = hall, startsAt = start.toInstant(), endsAt = end.toInstant(), title = "Lesson", bookedByMemberId = memberId),
            )
            return id
        }

        val over = seed(hour.minusHours(3), hour.minusHours(2))
        val underway = seed(hour.minusHours(1), hour.plusHours(3))

        val moveOver = org.admin.putJson("/t/${org.slug}/bookings/$over", change("Moved", start = hour.plusHours(5), end = hour.plusHours(6)))
        val moveStart = org.admin.putJson("/t/${org.slug}/bookings/$underway", change("Moved", start = hour.plusHours(1), end = hour.plusHours(3)))
        val endInPast = org.admin.putJson("/t/${org.slug}/bookings/$underway", change("Moved", start = hour.minusHours(1), end = hour.minusHours(1).plusMinutes(30)))
        val extend = org.admin.putJson("/t/${org.slug}/bookings/$underway", change("Extended", start = hour.minusHours(1), end = hour.plusHours(4)))
        // What it says can still be changed without touching the time
        val rename = org.admin.putJson("/t/${org.slug}/bookings/$over", change("Renamed"))

        moveOver.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(moveOver.text().contains("over"))
        moveStart.assertStatus(HttpStatusCode.BadRequest)
        assertTrue(moveStart.text().contains("started"))
        endInPast.assertStatus(HttpStatusCode.BadRequest)
        extend.assertStatus(HttpStatusCode.OK)
        assertEquals(hour.plusHours(4).toInstant(), stored(org, underway).endsAt)
        rename.assertStatus(HttpStatusCode.OK)
        assertEquals(hour.minusHours(3).toInstant(), stored(org, over).startsAt)
    }

    @Test
    fun `A change that is off the slot or has only one time is refused`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val id = bookAsync(org.admin, org.slug, hall, at(3, 9), at(3, 10))

        val off = org.admin.putJson("/t/${org.slug}/bookings/$id", change("Off", start = at(3, 9, 15), end = at(3, 10)))
        val half = org.admin.putJson("/t/${org.slug}/bookings/$id", change("Half", start = at(3, 9)))
        val noTitle = org.admin.putJson("/t/${org.slug}/bookings/$id", change(""))

        off.assertStatus(HttpStatusCode.BadRequest)
        half.assertStatus(HttpStatusCode.BadRequest)
        noTitle.assertStatus(HttpStatusCode.BadRequest)
        assertEquals(1, stored(org, id).revision)
    }

    @Test
    fun `Cancelling keeps the booking frees the time and tells who did it and a second time finds nothing`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val (member, memberId) = org.addMember()
        val id = bookAsync(member, org.slug, hall, at(3, 9), at(3, 10))
        val adminId = factory.repos.members.ofTenant(org.tenantId).first { it.role == MemberRole.Admin }.id

        val cancel = org.admin.deleteIt("/t/${org.slug}/bookings/$id")
        val again = org.admin.deleteIt("/t/${org.slug}/bookings/$id")

        cancel.assertStatus(HttpStatusCode.NoContent)
        again.assertStatus(HttpStatusCode.NotFound)
        val stored = stored(org, id)
        assertNotNull(stored.cancelledAt)
        assertEquals(adminId, stored.cancelledByMemberId)
        assertEquals(memberId, stored.bookedByMemberId)
        assertEquals(2, telegramMessages(org).size)
        bookAsync(member, org.slug, hall, at(3, 9), at(3, 10))
        member.putJson("/t/${org.slug}/bookings/$id", change("Back")).assertStatus(HttpStatusCode.NotFound)
    }

    @Test
    fun `Another organisations booking is not found to read change or cancel`() = runBlocking {
        val org = factory.createOrg()
        val other = factory.createOrg()
        val theirs = bookAsync(other.admin, other.slug, other.addFacility("Theirs"), at(3, 9), at(3, 10))

        val responses = listOf(
            org.admin.get("/t/${org.slug}/bookings/$theirs"),
            org.admin.putJson("/t/${org.slug}/bookings/$theirs", change("Taken")),
            org.admin.deleteIt("/t/${org.slug}/bookings/$theirs"),
            // With the address of the organisation it is in, which they aren't
            org.admin.deleteIt("/t/${other.slug}/bookings/$theirs"),
        )

        assertEquals(listOf(HttpStatusCode.NotFound), responses.map { it.status }.distinct())
        assertNull(stored(other, theirs).cancelledAt)
        assertEquals("Lesson", stored(other, theirs).title)
    }

    @Test
    fun `A change is only looked at from somebody who can make it`() = runBlocking {
        val org = factory.createOrg()
        val (booker, _) = org.addMember()
        val (stranger, _) = org.addMember()
        val id = bookAsync(booker, org.slug, org.addFacility("Hall"), at(3, 9), at(3, 10))
        val wrong = change("")

        booker.putJson("/t/${org.slug}/bookings/$id", wrong).assertStatus(HttpStatusCode.BadRequest)
        stranger.putJson("/t/${org.slug}/bookings/$id", wrong).assertStatus(HttpStatusCode.Forbidden)
        booker.putJson("/t/${org.slug}/bookings/${UUID.randomUUID()}", wrong).assertStatus(HttpStatusCode.NotFound)
        assertEquals("Lesson", stored(org, id).title)
    }

    @Test
    fun `Someone waiting to be let in cannot book`() = runBlocking {
        val org = factory.createOrg()
        val hall = org.addFacility("Hall")
        val (waiting, _) = org.addMember(status = MemberStatus.Pending)

        val response = waiting.postJson("/t/${org.slug}/bookings", book(hall, at(3, 9), at(3, 10)))

        response.assertStatus(HttpStatusCode.Forbidden)
        assertEquals(0, count(org))
    }
}
