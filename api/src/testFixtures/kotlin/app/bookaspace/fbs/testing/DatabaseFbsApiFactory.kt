package app.bookaspace.fbs.testing

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.PhoneNumbers
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.Facility
import app.bookaspace.fbs.data.entities.FacilityUnitAccess
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.OrgUnit
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Tenant
import app.bookaspace.fbs.data.entities.Tenants
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.telemetry.FbsMetrics
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import app.bookaspace.fbs.data.entities.Booking as DataBooking

/**
 * The API with its database, seeded with an organisation of its own and the people (see [Users]) and facilities the tests of the phone number sign-in
 * book with.
 *
 * Every factory gets a tenant of its own in the shared test database, so tests don't see each other's data.
 */
open class DatabaseFbsApiFactory(metrics: FbsMetrics? = null, clock: Clock? = null) : FbsApiFactory(metrics, clock) {
    private val database: TestDatabase = runBlocking { TestDatabase.shared() }

    /** For adding to and looking at what is stored. */
    val db: Database = database.connect()

    val tenantId: UUID = UUID.randomUUID()
    private val units = mutableMapOf<String, UUID>()

    val slug: String = "t${tenantId.toString().replace("-", "")}".substring(0, 12)

    init {
        runBlocking { seed() }
    }

    private suspend fun seed() {
        db.insert(Tenants, Tenant(id = tenantId, slug = slug, name = "Test"))
        for (unit in listOf("Alpha", "Bravo", "Charlie")) {
            val id = UUID.randomUUID()
            units[unit] = id
            db.insert(Units, OrgUnit(id = id, tenantId = tenantId, name = unit))
        }

        addUser("Alpha", "CPT Booker", Users.BOOKER, "1001", "Unit")
        addUser("Alpha", "LTA Same Unit", Users.SAME_UNIT, "1002", "Unit")
        addUser("Bravo", "3SG Everyone", Users.ALL_GROUP, "1003", "All")
        addUser("Bravo", "PTE Other Unit", Users.OTHER_UNIT, "1004", "Unit")
        addUser("Charlie", "MAJ Admin", Users.ADMIN, "1005", "None", isAdmin = true)

        addFacility("Eiger", "Parade Square", all = true)
        addFacility("Field", "Sports", all = false, "Alpha", "Bravo")
        addFacility("Gym", "Sports", all = false, "Bravo")
    }

    private suspend fun addFacility(name: String, group: String, all: Boolean, vararg unitNames: String) {
        val id = UUID.randomUUID()
        db.insert(Facilities, Facility(id = id, tenantId = tenantId, name = name, group = group, availableToAll = all))
        for (unit in unitNames) {
            db.insert(FacilityUnitAccesses, FacilityUnitAccess(id = UUID.randomUUID(), tenantId = tenantId, facilityId = id, unitId = units.getValue(unit)))
        }
    }

    /** Adds someone to the users, as if they were there before the test. */
    suspend fun addUser(unit: String, name: String, phone: String, telegramChatId: String?, notificationGroup: String, isAdmin: Boolean = false) {
        val unitId = units.getOrPut(unit) {
            UUID.randomUUID().also { db.insert(Units, OrgUnit(id = it, tenantId = tenantId, name = unit)) }
        }

        db.insert(
            TenantMembers,
            TenantMember(
                id = UUID.randomUUID(),
                tenantId = tenantId,
                unitId = unitId,
                displayName = name,
                phone = PhoneNumbers.toStored(phone),
                legacyChatId = if (telegramChatId.isNullOrEmpty()) null else telegramChatId,
                notificationScope = NotificationScope.entries.first { it.name.equals(notificationGroup, ignoreCase = true) },
                role = if (isAdmin) MemberRole.Admin else MemberRole.Member,
            ),
        )
    }

    /** Adds a booking, as if it was made before the test. */
    suspend fun addBooking(booking: Booking) = addBookings(listOf(booking))

    /**
     * Adds a lot of bookings before the test starts, quicker than one at a time. Someone who booked and isn't a member, as with people who have since left,
     * is kept as a member who has left.
     */
    suspend fun addBookings(bookings: List<Booking>) {
        val facilities = db.select(Facilities, "WHERE TenantId = ?", tenantId).associateBy { it.name }
        val members = db.select(TenantMembers, "WHERE TenantId = ?", tenantId).filter { it.phone != null }.associateBy { it.phone!! }.toMutableMap()
        val now = Instant.now()

        val rows = mutableListOf<DataBooking>()
        for (booking in bookings) {
            val phone = PhoneNumbers.toStored(booking.userPhone)!!
            val member = members.getOrPut(phone) {
                TenantMember(id = UUID.randomUUID(), tenantId = tenantId, displayName = "Former member", phone = phone, status = MemberStatus.Removed)
                    .also { db.insert(TenantMembers, it) }
            }

            rows += DataBooking(
                id = if (booking.id == UUID(0, 0)) UUID.randomUUID() else booking.id,
                tenantId = tenantId,
                facilityId = facilities.getValue(booking.facilityName!!).id,
                startUtc = booking.startDateTime!!.toInstant(),
                endUtc = booking.endDateTime!!.toInstant(),
                conduct = booking.conduct ?: "",
                description = booking.description,
                pocName = booking.pocName,
                pocPhone = booking.pocPhone,
                bookedByMemberId = member.id,
                unitId = member.unitId,
                createdAt = now,
                updatedAt = now,
            )
        }

        rows.chunked(500).forEach { db.insertAll(Bookings, it) }
    }

    /** How many bookings are stored, leaving out those that were cancelled. */
    suspend fun storedBookingCount(): Int = db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ? AND CancelledAt IS NULL", tenantId).toInt()

    /** The ID of the member with the phone number, as they were seeded. */
    suspend fun memberIdOf(phone: String): UUID =
        db.queryOne("SELECT Id FROM TenantMember WHERE TenantId = ? AND Phone = ?", tenantId, PhoneNumbers.toStored(phone)) { it.uuid(1) }!!

    /** The Telegram chat the user has linked, as stored. */
    suspend fun telegramChatIdOf(phone: String): String? =
        db.query("SELECT LegacyChatId FROM TenantMember WHERE TenantId = ? AND Phone = ?", tenantId, PhoneNumbers.toStored(phone)) { it.stringOrNull(1) }.first()

    /**
     * Login codes are for a phone number, not a tenant, so ones left by an earlier test would still be
     * there, and stop the next from asking for another.
     */
    suspend fun clearLoginCodes() {
        db.execute("DELETE FROM LoginOtp")
    }

    /** How many login codes are stored. */
    suspend fun storedCodeCount(): Int = db.count("SELECT COUNT(*) FROM LoginOtp").toInt()

    /** Makes the login code that was sent to the phone look like it was sent a while ago. */
    suspend fun ageCode(phone: String, age: java.time.Duration) {
        db.execute("UPDATE LoginOtp SET CreatedAt = ? WHERE Phone = ?", Instant.now().minus(age), PhoneNumbers.toStored(phone))
    }

    override fun configure() {
        super.configure()
        useSetting("ConnectionStrings:db", database.connectionString.toAdoNetString())
        useSetting("Storage:TenantSlug", slug)
        // Every test's API shares the one outbox table, and only this one's messages are its to send
        useSetting("Outbox:TenantId", tenantId.toString())
        // Looks often, as messages written by another instance are only found that way
        useSetting("Outbox:PollInterval", "00:00:01")
        // Not looked at in the background, as what the gauges say is the same for every app, and the tests that read them look when they want to
        useSetting("Metrics:DatabaseGauges:Interval", "00:00:00")
    }

    override fun onClose() {
        db.close()
    }
}
