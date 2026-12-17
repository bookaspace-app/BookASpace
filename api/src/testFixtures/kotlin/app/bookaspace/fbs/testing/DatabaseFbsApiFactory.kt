package app.bookaspace.fbs.testing

import app.bookaspace.fbs.bookings.Booking as StoredBooking
import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.PhoneNumbers
import app.bookaspace.fbs.data.Repositories
import app.bookaspace.fbs.entities.Booking
import app.bookaspace.fbs.facilities.Facility
import app.bookaspace.fbs.members.Member
import app.bookaspace.fbs.members.MemberRole
import app.bookaspace.fbs.members.MemberStatus
import app.bookaspace.fbs.members.NotificationScope
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.tenants.Team
import app.bookaspace.fbs.tenants.Tenant
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking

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

    /** The same, through the repositories. */
    val repos = Repositories(db)

    val tenantId: UUID = UUID.randomUUID()
    private val teams = mutableMapOf<String, UUID>()

    val slug: String = "t${tenantId.toString().replace("-", "")}".substring(0, 12)

    init {
        runBlocking { seed() }
    }

    private suspend fun seed() {
        repos.tenants.insert(Tenant(id = tenantId, slug = slug, name = "Test"))
        for (team in listOf("Alpha", "Bravo", "Charlie")) {
            val id = UUID.randomUUID()
            teams[team] = id
            repos.tenants.insertTeam(Team(id = id, tenantId = tenantId, name = team))
        }

        addUser("Alpha", "CPT Booker", Users.BOOKER, "1001", "Team")
        addUser("Alpha", "LTA Same Unit", Users.SAME_UNIT, "1002", "Team")
        addUser("Bravo", "3SG Everyone", Users.ALL_GROUP, "1003", "All")
        addUser("Bravo", "PTE Other Unit", Users.OTHER_UNIT, "1004", "Team")
        addUser("Charlie", "MAJ Admin", Users.ADMIN, "1005", "None", isAdmin = true)

        addFacility("Eiger", "Parade Square", all = true)
        addFacility("Field", "Sports", all = false, "Alpha", "Bravo")
        addFacility("Gym", "Sports", all = false, "Bravo")
    }

    private suspend fun addFacility(name: String, category: String, all: Boolean, vararg teamNames: String) {
        repos.facilities.insert(
            Facility(id = UUID.randomUUID(), tenantId = tenantId, name = name, category = category, isAvailableToAll = all, teamIds = teamNames.map { teams.getValue(it) }.toSet()),
        )
    }

    /** Adds someone to the users, as if they were there before the test. */
    suspend fun addUser(team: String, name: String, phone: String, telegramChatId: String?, notificationGroup: String, isAdmin: Boolean = false) {
        val teamId = teams.getOrPut(team) {
            UUID.randomUUID().also { repos.tenants.insertTeam(Team(id = it, tenantId = tenantId, name = team)) }
        }

        repos.members.insert(
            Member(
                id = UUID.randomUUID(),
                tenantId = tenantId,
                teamId = teamId,
                displayName = name,
                phone = PhoneNumbers.toStored(phone),
                legacyTelegramChatId = if (telegramChatId.isNullOrEmpty()) null else telegramChatId,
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
        val facilities = repos.facilities.ofTenant(tenantId).associateBy { it.name }
        val members = repos.members.ofTenant(tenantId).filter { it.phone != null }.associateBy { it.phone!! }.toMutableMap()
        val now = Instant.now()

        val rows = mutableListOf<StoredBooking>()
        for (booking in bookings) {
            val phone = PhoneNumbers.toStored(booking.userPhone)!!
            val member = members.getOrPut(phone) {
                Member(id = UUID.randomUUID(), tenantId = tenantId, displayName = "Former member", phone = phone, status = MemberStatus.Removed)
                    .also { repos.members.insert(it) }
            }

            rows += StoredBooking(
                id = if (booking.id == UUID(0, 0)) UUID.randomUUID() else booking.id,
                tenantId = tenantId,
                facilityId = facilities.getValue(booking.facilityName!!).id,
                startsAt = booking.startDateTime!!.toInstant(),
                endsAt = booking.endDateTime!!.toInstant(),
                title = booking.conduct ?: "",
                description = booking.description,
                contactName = booking.pocName,
                contactPhone = booking.pocPhone,
                bookedByMemberId = member.id,
                teamId = member.teamId,
                createdAt = now,
                updatedAt = now,
            )
        }

        repos.bookings.insertAll(rows)
    }

    /** How many bookings are stored, leaving out those that were cancelled. */
    suspend fun storedBookingCount(): Int = repos.bookings.countActive(tenantId).toInt()

    /** The ID of the member with the phone number, as they were seeded. */
    suspend fun memberIdOf(phone: String): UUID = repos.members.findByPhone(tenantId, PhoneNumbers.toStored(phone)!!)!!.id

        /** The Telegram chat the user has linked, as stored. */
    suspend fun telegramChatIdOf(phone: String): String? = repos.members.findByPhone(tenantId, PhoneNumbers.toStored(phone)!!)!!.legacyTelegramChatId

    /**
     * Login codes are for a phone number, not a tenant, so ones left by an earlier test would still be
     * there, and stop the next from asking for another.
     */
    suspend fun clearLoginCodes() {
        repos.phoneSignIn.deleteLoginCodesBefore(Instant.parse("9999-01-01T00:00:00Z"))
    }

    /** How many login codes are stored. */
    suspend fun storedCodeCount(): Int = repos.phoneSignIn.loginCodeCount().toInt()

    /** Makes the login code that was sent to the phone look like it was sent a while ago. */
    suspend fun ageCode(phone: String, age: java.time.Duration) {
        val phoneNumber = PhoneNumbers.toStored(phone)!!
        val code = repos.phoneSignIn.findLoginCode(phoneNumber) ?: return
        repos.phoneSignIn.saveLoginCode(code.copy(createdAt = Instant.now().minus(age)))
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
