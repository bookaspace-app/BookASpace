package app.bookaspace.fbs.repository

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.PhoneNumbers
import app.bookaspace.fbs.data.entities.FacilityUnitAccesses
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.LoginOtp
import app.bookaspace.fbs.data.entities.LoginOtps
import app.bookaspace.fbs.data.entities.MemberRole
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.NotificationScope
import app.bookaspace.fbs.data.entities.RosterEntries
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.Units
import app.bookaspace.fbs.entities.Facility
import app.bookaspace.fbs.entities.NominalRoll
import app.bookaspace.fbs.entities.Otp
import app.bookaspace.fbs.entities.User
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID

/** Facilities from the tenant's, with the units that can book them as their scope. */
class DatabaseFacilityRepository(private val db: Database, private val tenant: DefaultTenant) : FacilityRepository {
    override suspend fun getList(): List<Facility> {
        val tenantId = tenant.getId()
        val facilities = db.select(Facilities, "WHERE TenantId = ? ORDER BY Name", tenantId)
        val units = db.select(Units, "WHERE TenantId = ?", tenantId).associate { it.id to it.name }
        val access = db.select(FacilityUnitAccesses, "WHERE TenantId = ?", tenantId).groupBy({ it.facilityId }, { units[it.unitId] })

        return facilities.map { f -> toFacility(f, (access[f.id] ?: emptyList()).filterNotNull().sortedWith(ORDINAL)) }
    }

    override suspend fun find(predicate: (Facility) -> Boolean): Facility? = getList().singleMatchOrNull(predicate)

    override suspend fun get(predicate: (Facility) -> Boolean): Facility = getList().singleMatch(predicate)

    override suspend fun insert(entity: Facility): Facility = throw NotImplementedError()

    override suspend fun update(entity: Facility): Facility = throw NotImplementedError()

    override suspend fun delete(predicate: (Facility) -> Boolean) = throw NotImplementedError()

    /**
     * A facility that nobody can book has no scope at all, which is different to one whose scope is
     * empty, and is how the API has always told them apart.
     */
    private fun toFacility(facility: app.bookaspace.fbs.data.entities.Facility, unitNames: List<String>) =
        Facility(
            name = facility.name,
            group = facility.group,
            scope = if (facility.availableToAll) listOf("All") else unitNames.ifEmpty { null },
        )

    private companion object {
        /** `Order()` on strings in C# is the culture's; names are compared as they are. */
        val ORDINAL = compareBy<String> { it }
    }
}

class DatabaseNominalRollRepository(private val db: Database, private val tenant: DefaultTenant) : NominalRollRepository {
    override suspend fun getList(): List<NominalRoll> {
        val tenantId = tenant.getId()
        return db.select(RosterEntries, "WHERE TenantId = ? ORDER BY Name", tenantId)
            .map { NominalRoll(name = it.name, unit = it.unit, phone = PhoneNumbers.toApi(it.phone)) }
    }

    override suspend fun find(predicate: (NominalRoll) -> Boolean): NominalRoll? = getList().singleMatchOrNull(predicate)

    override suspend fun get(predicate: (NominalRoll) -> Boolean): NominalRoll = getList().singleMatch(predicate)

    override suspend fun insert(entity: NominalRoll): NominalRoll = throw NotImplementedError()

    override suspend fun update(entity: NominalRoll): NominalRoll = throw NotImplementedError()

    override suspend fun delete(predicate: (NominalRoll) -> Boolean) = throw NotImplementedError()
}

class DatabaseOtpRepository(private val db: Database, private val clock: Clock = Clock.systemUTC()) : OtpRepository {
    override suspend fun getList(): List<Otp> = db.select(LoginOtps).map(::toOtp)

    override suspend fun find(predicate: (Otp) -> Boolean): Otp? = getList().singleMatchOrNull(predicate)

    override suspend fun get(predicate: (Otp) -> Boolean): Otp = getList().singleMatch(predicate)

    override suspend fun insert(entity: Otp): Otp {
        db.insert(
            LoginOtps,
            LoginOtp(
                id = UUID.randomUUID(),
                phone = PhoneNumbers.toStored(entity.phone)!!,
                codeHash = entity.code!!,
                createdAt = entity.createdAt?.toInstant() ?: clock.instant(),
            ),
        )
        return entity
    }

    override suspend fun update(entity: Otp): Otp {
        val phone = PhoneNumbers.toStored(entity.phone)!!
        val code = entity.code!!
        val createdAt = entity.createdAt?.toInstant() ?: clock.instant()
        db.execute("UPDATE LoginOtp SET CodeHash = ?, CreatedAt = ? WHERE Phone = ?", code, createdAt, phone)
        return entity
    }

    override suspend fun delete(predicate: (Otp) -> Boolean) {
        for (otp in getList().filter(predicate)) {
            db.execute("DELETE FROM LoginOtp WHERE Phone = ?", PhoneNumbers.toStored(otp.phone)!!)
        }
    }

    private fun toOtp(otp: LoginOtp) = Otp(phone = PhoneNumbers.toApi(otp.phone), code = otp.codeHash, createdAt = otp.createdAt.atOffset(ZoneOffset.UTC))
}

/** Users from the tenant's members, shaped the way the API has always shown them. */
class DatabaseUserRepository(private val db: Database, private val tenant: DefaultTenant) : UserRepository {
    override suspend fun getList(): List<User> {
        val tenantId = tenant.getId()
        val members = db.select(TenantMembers, "WHERE TenantId = ? AND Status <> ? ORDER BY CreatedAt", tenantId, MemberStatus.Removed)
        val units = db.select(Units, "WHERE TenantId = ?", tenantId).associate { it.id to it.name }
        return members.map { member ->
            User(
                unit = member.unitId?.let { units[it] },
                name = member.displayName,
                phone = PhoneNumbers.toApi(member.phone),
                telegramChatId = member.legacyChatId,
                notificationGroup = member.notificationScope.toString(),
                isAdmin = member.role == MemberRole.Admin,
            )
        }
    }

    override suspend fun getByPhone(): Map<String, User> {
        val byPhone = LinkedHashMap<String, User>()
        for (user in getList()) {
            user.phone?.let { byPhone.putIfAbsent(it, user) }
        }

        return byPhone
    }

    override suspend fun find(predicate: (User) -> Boolean): User? = getList().singleMatchOrNull(predicate)

    override suspend fun get(predicate: (User) -> Boolean): User = getList().singleMatch(predicate)

    override suspend fun insert(entity: User): User = throw NotImplementedError()

    /** Saves what the API changes about a user: the Telegram chat, whether they are an admin, and who they hear about. */
    override suspend fun update(entity: User): User {
        val tenantId = tenant.getId()
        val phone = PhoneNumbers.toStored(entity.phone)
        val member = db.selectOne(TenantMembers, "WHERE TenantId = ? AND Phone <=> ? AND Status <> ?", tenantId, phone, MemberStatus.Removed)
            ?: throw IllegalStateException("The user is not a member.")

        db.execute(
            "UPDATE TenantMember SET LegacyChatId = ?, Role = ?, NotificationScope = ? WHERE Id = ?",
            if (entity.telegramChatId.isNullOrBlank()) null else entity.telegramChatId,
            if (entity.isAdmin) MemberRole.Admin else MemberRole.Member,
            toScope(entity.notificationGroup),
            member.id,
        )
        return entity
    }

    override suspend fun delete(predicate: (User) -> Boolean) = throw NotImplementedError()

    private fun toScope(group: String?): NotificationScope = NotificationScope.entries.firstOrNull { it.name.equals(group, ignoreCase = true) } ?: NotificationScope.None
}
