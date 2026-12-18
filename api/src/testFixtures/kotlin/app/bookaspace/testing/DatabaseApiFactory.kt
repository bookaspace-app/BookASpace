package app.bookaspace.testing

import app.bookaspace.bookings.Booking as StoredBooking
import app.bookaspace.data.Database
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.data.Repositories
import app.bookaspace.endpoints.booking.PhoneBooking
import app.bookaspace.facilities.Facility
import app.bookaspace.members.Member
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.telemetry.BookASpaceMetrics
import app.bookaspace.tenants.Team
import app.bookaspace.tenants.Tenant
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
open class DatabaseApiFactory(metrics: BookASpaceMetrics? = null, clock: Clock? = null) : ApiFactory(metrics, clock) {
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
        for (team in listOf("Design team", "Support team", "Ops team")) {
            val id = UUID.randomUUID()
            teams[team] = id
            repos.tenants.insertTeam(Team(id = id, tenantId = tenantId, name = team))
        }

        addUser("Design team", "Sam Booker", Users.BOOKER, "1001", "Team")
        addUser("Design team", "Alex Teammate", Users.SAME_TEAM, "1002", "Team")
        addUser("Support team", "Jo Everyone", Users.ALL_GROUP, "1003", "All")
        addUser("Support team", "Kim Other Team", Users.OTHER_TEAM, "1004", "Team")
        addUser("Ops team", "Pat Admin", Users.ADMIN, "1005", "None", isAdmin = true)

        addFacility("Eiger", "Main Hall", all = true)
        addFacility("Field", "Sports", all = false, "Design team", "Support team")
        addFacility("Gym", "Sports", all = false, "Support team")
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
    suspend fun addBooking(booking: PhoneBooking) = addBookings(listOf(booking))

    /**
     * Adds a lot of bookings before the test starts, quicker than one at a time. Someone who booked and isn't a member, as with people who have since left,
     * is kept as a member who has left.
     */
    suspend fun addBookings(bookings: List<PhoneBooking>) {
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
                title = booking.title ?: "",
                description = booking.description,
                contactName = booking.contactName,
                contactPhone = booking.contactPhone,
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
        useSetting("bookaspace.database.url", database.settings.url)
        database.settings.user?.let { useSetting("bookaspace.database.user", it) }
        database.settings.password?.let { useSetting("bookaspace.database.password", it) }
        useSetting("bookaspace.phoneTenantSlug", slug)
        // Every test's API shares the one outbox table, and only this one's messages are its to send
        useSetting("bookaspace.outbox.tenantId", tenantId.toString())
        // Looks often, as messages written by another instance are only found that way
        useSetting("bookaspace.outbox.pollInterval", "PT1S")
        // Not looked at in the background, as what the gauges say is the same for every app, and the tests that read them look when they want to
        useSetting("bookaspace.databaseGaugesInterval", "PT0S")
    }

    override fun onClose() {
        db.close()
    }
}
